(ns proton-pass.card-fill-browser-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.card-fill :as card-fill]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(defrecord SavedCard [card reads]
  pass-cli/Credentials
  (field! [_ _item-field _reason] nil)
  (one-time-code! [_ _item _reason] nil)
  (login-urls! [_ _item _reason] nil)
  (card! [_ _item _reason] (swap! reads inc) card))

(defn- checkout-page
  "Answer the checkout page, which embeds the card field from another site, and the field itself."
  [port path]
  (if (= "/checkout" path)
    (str "<!doctype html><input id=\"securityCode\"><iframe src=\"http://fields.example:" port "/field\"></iframe>")
    "<!doctype html><form><input id=\"cardNumber\"><input id=\"securityCode\"></form>"))

(defn- nested-checkout-page
  "Answer a checkout whose card field sits under a same-site frame of other content, then a shop frame."
  [port path]
  (case path
    "/checkout" (str "<!doctype html><input id=\"securityCode\">"
                     "<iframe src=\"http://ugc.shop.example:" port "/ad\"></iframe>")
    "/ad" (str "<!doctype html><iframe src=\"http://shop.example:" port "/inner\"></iframe>")
    "/inner" (str "<!doctype html><iframe src=\"http://fields.example:" port "/field\"></iframe>")
    (checkout-page port path)))

(defn- sandboxed-checkout-page
  "Answer a checkout whose card field frame is sandboxed, so its document has an opaque origin."
  [port path]
  (if (= "/checkout" path)
    (str "<!doctype html><body style=\"margin:0\"><iframe style=\"border:0;width:400px;height:200px\""
         " sandbox=\"allow-scripts allow-forms\" src=\"http://fields.example:" port "/field\"></iframe>"
         "<input id=\"securityCode\">")
    (checkout-page port path)))

(defn- stop-checkout-browser!
  "Stop the browser with its helpers and the checkout server, then delete the temporary profile."
  [{:keys [^Process browser server profile-dir]}]
  (when browser
    (let [processes (cons (.toHandle browser) (iterator-seq (.iterator (.descendants (.toHandle browser)))))]
      (run! #(.destroyForcibly ^ProcessHandle %) processes)
      (run! #(.get (.onExit ^ProcessHandle %) 5 TimeUnit/SECONDS) processes)))
  (when server
    ((:stop! server)))
  (when profile-dir
    (loop [attempts 20]
      (doseq [entry (reverse (file-seq (io/file profile-dir)))]
        (io/delete-file entry true))
      (when (and (.exists (io/file profile-dir)) (pos? attempts))
        (Thread/sleep 100)
        (recur (dec attempts))))))

(defn- devtools-endpoint!
  "Wait for Chromium to publish its DevTools port in the profile directory."
  [profile-dir]
  (let [port-file (io/file profile-dir "DevToolsActivePort")]
    (loop [attempts 100]
      (cond
        (and (.exists port-file) (seq (slurp port-file)))
        (str "http://127.0.0.1:" (first (str/split-lines (slurp port-file))))
        (zero? attempts) (throw (ex-info "Chromium did not publish a DevTools port" {}))
        :else (do (Thread/sleep 100) (recur (dec attempts)))))))

(defn- checkout-browser!
  "Serve a checkout on shop.example with its card field on fields.example, opened in headless Chromium."
  ([] (checkout-browser! checkout-page))
  ([answer]
   (let [acquired (atom {:server (loopback/answering-server! answer)})]
     (try
       (swap! acquired assoc :profile-dir
              (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0))))
       (swap! acquired assoc :browser
              (.start (ProcessBuilder. ["chromium-browser" "--headless=new" "--no-first-run" "--disable-breakpad"
                                        "--disable-crash-reporter" "--password-store=basic"
                                        "--host-resolver-rules=MAP *.example 127.0.0.1"
                                        "--remote-debugging-port=0" (str "--user-data-dir=" (:profile-dir @acquired))
                                        (str "http://shop.example:" (:port (:server @acquired)) "/checkout")])))
       (let [{:keys [server profile-dir]} @acquired]
         (assoc @acquired
                :endpoint (devtools-endpoint! profile-dir)
                :shop-origin (str "http://shop.example:" (:port server))
                :field-origin (str "http://fields.example:" (:port server))))
       (catch Exception failure
         (stop-checkout-browser! @acquired)
         (throw failure))))))

(defn- on-target!
  "Run work on the first listed target that is a page or frame on the given origin."
  [endpoint target-type origin work]
  (devtools/with-target! endpoint (constantly true)
    (fn [targets] (first (filter #(and (= target-type (:type %)) (str/starts-with? (str (:url %)) origin)) targets)))
    work))

(defn- field-value!
  "Read the security code field of the page or frame on an origin, nil while it is not loaded."
  [endpoint target-type origin]
  (try
    (on-target! endpoint target-type origin
                (fn [cdp!]
                  (get-in (cdp! "Runtime.evaluate" {:expression "document.querySelector('#securityCode')?.value"
                                                    :returnByValue true})
                          [:result :value])))
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn- await-card-field!
  "Wait until the card field's frame is listed and its field has loaded."
  [{:keys [endpoint field-origin]}]
  (loop [attempts 100]
    (cond
      (some? (field-value! endpoint "iframe" field-origin)) true
      (zero? attempts) (throw (ex-info "The card field did not load" {}))
      :else (do (Thread/sleep 50) (recur (dec attempts))))))

(defn- card-fill-attempt!
  "Fill the code for a checkout request and read both fields and the number of card reads back."
  ([browser overrides] (card-fill-attempt! browser overrides {}))
  ([{:keys [endpoint shop-origin field-origin] :as browser} overrides effects]
   (await-card-field! browser)
   (let [reads (atom 0)]
     {:outcome (try (card-fill/fill-card-code!
                     (->SavedCard {:ending "1111" :security-code "123"} reads)
                     (merge {:with-target! #(devtools/with-target! endpoint (constantly true) %1 %2)} effects)
                     (merge {:vault "Agent Vault" :item "Example Card" :card-ending "1111"
                             :page-origins [shop-origin] :field-origin field-origin
                             :selector "#securityCode" :purpose "Browser suite"}
                            overrides))
                    (catch clojure.lang.ExceptionInfo e {:refusal (:reason (ex-data e))}))
      :card-reads @reads
      :card-field (field-value! endpoint "iframe" field-origin)
      :checkout-field (field-value! endpoint "page" shop-origin)})))

(defflow real-card-field-in-a-cross-site-frame-receives-the-code-flow
  {:init checkout-browser! :cleanup stop-checkout-browser!}
  (flow/flow "the code lands in the card field's own frame and nowhere on the checkout page"
             [browser (flow/get-state identity)
              attempt (flow/invoke #(card-fill-attempt! browser {}))]
             (match? {:outcome {:filled :card-code :card-ending "1111"}
                      :card-reads 1 :card-field "123" :checkout-field ""}
                     attempt)))

(defflow card-field-on-the-browsers-own-socket-receives-the-code-flow
  {:init checkout-browser! :cleanup stop-checkout-browser!}
  (flow/flow "over the browser's own socket, the frame under the checkout page is found and receives the code"
             [{:keys [endpoint] :as browser} (flow/get-state identity)
              :let [with-target! (fn [choose-target work]
                                   (devtools/with-browser-target! (loopback/browser-socket! endpoint)
                                     choose-target work))]
              attempt (flow/invoke #(card-fill-attempt! browser {} {:with-target! with-target!}))]
             (match? {:outcome {:filled :card-code :card-ending "1111"}
                      :card-reads 1 :card-field "123" :checkout-field ""}
                     attempt)))

(defflow real-card-field-of-an-unexpected-origin-receives-nothing-flow
  {:init checkout-browser! :cleanup stop-checkout-browser!}
  (flow/flow "a card field whose origin is not the expected one is not found and stays empty"
             [browser (flow/get-state identity)
              attempt (flow/invoke #(card-fill-attempt! browser {:field-origin "http://fields.example.invalid"}))]
             (match? {:outcome {:refusal :card-field-not-found} :card-field "" :checkout-field ""} attempt)))

(defflow card-field-whose-parent-page-changed-origin-receives-nothing-flow
  {:init checkout-browser! :cleanup stop-checkout-browser!}
  (flow/flow "the code is refused when the field's parent page is no longer on an expected origin"
             [{:keys [endpoint field-origin] :as browser} (flow/get-state identity)
              attempt (flow/invoke #(card-fill-attempt!
                                     browser
                                     {:page-origins ["http://elsewhere.example"]}
                                     {:with-target! (fn [_choose-target work]
                                                      (on-target! endpoint "iframe" field-origin work))}))]
             (match? {:outcome {:refusal :parent-origin-mismatch}
                      :card-reads 0 :card-field "" :checkout-field ""} attempt)))

(defflow card-field-under-a-same-site-frame-of-other-content-receives-nothing-flow
  {:init #(checkout-browser! nested-checkout-page) :cleanup stop-checkout-browser!}
  (flow/flow "every page above the card field must be on a checkout origin, not only the nearest one"
             [browser (flow/get-state identity)
              attempt (flow/invoke #(card-fill-attempt! browser {}))]
             (match? {:outcome {:refusal :parent-origin-mismatch}
                      :card-reads 0 :card-field "" :checkout-field ""} attempt)))

(defn- answering-ancestors
  "Wrap a DevTools target so the pre-read ancestor query answers with the given origins."
  [cdp! ancestors]
  (fn [method params]
    (if (and (= "Runtime.callFunctionOn" method) (empty? (:arguments params)))
      {:result {:value ancestors}}
      (cdp! method params))))

(defflow in-document-check-refuses-a-card-field-under-a-frame-of-other-content-flow
  {:init #(checkout-browser! nested-checkout-page) :cleanup stop-checkout-browser!}
  (flow/flow "with the pre-read check answered by a stale listing, the insertion still checks every ancestor"
             [{:keys [endpoint shop-origin] :as browser} (flow/get-state identity)
              :let [with-target! (fn [choose-target work]
                                   (devtools/with-target! endpoint (constantly true) choose-target
                                     (fn [cdp!] (work (answering-ancestors cdp! [shop-origin])))))]
              attempt (flow/invoke #(card-fill-attempt! browser {} {:with-target! with-target!}))]
             (match? {:outcome {:refusal :parent-origin-mismatch}
                      :card-reads 1 :card-field "" :checkout-field ""} attempt)))

(defn- click-into-card-field!
  "Click into the card field frame at the top left of the checkout page, as a user would."
  [{:keys [endpoint shop-origin] :as browser}]
  (await-card-field! browser)
  (on-target! endpoint "page" shop-origin
              (fn [cdp!]
                (doseq [event ["mousePressed" "mouseReleased"]]
                  (cdp! "Input.dispatchMouseEvent" {:type event :x 50 :y 15 :button "left" :clickCount 1})))))

(defflow sandboxed-card-field-is-refused-before-the-card-is-read-flow
  {:init #(checkout-browser! sandboxed-checkout-page) :cleanup stop-checkout-browser!}
  (flow/flow "a sandboxed frame has an opaque origin whatever its URL says, even after a click into it"
             [browser (flow/get-state identity)
              _ (flow/invoke #(click-into-card-field! browser))
              attempt (flow/invoke #(card-fill-attempt! browser {}))]
             (match? {:outcome {:refusal :origin-mismatch}
                      :card-reads 0 :card-field "" :checkout-field ""} attempt)))

(defn- answering-frame-origin
  "Wrap a DevTools target so its frame tree vouches for the given document origin."
  [cdp! origin]
  (fn [method params]
    (cond-> (cdp! method params)
      (= "Page.getFrameTree" method) (assoc-in [:frameTree :frame :securityOrigin] origin))))

(defflow in-document-check-refuses-a-sandboxed-card-field-flow
  {:init #(checkout-browser! sandboxed-checkout-page) :cleanup stop-checkout-browser!}
  (flow/flow "with the frame tree vouching for the field origin, the insertion still checks the real origin"
             [{:keys [endpoint field-origin] :as browser} (flow/get-state identity)
              :let [with-target! (fn [choose-target work]
                                   (devtools/with-target! endpoint (constantly true) choose-target
                                     (fn [cdp!] (work (answering-frame-origin cdp! field-origin)))))]
              _ (flow/invoke #(click-into-card-field! browser))
              attempt (flow/invoke #(card-fill-attempt! browser {} {:with-target! with-target!}))]
             (match? {:outcome {:refusal :origin-mismatch}
                      :card-reads 1 :card-field "" :checkout-field ""} attempt)))
