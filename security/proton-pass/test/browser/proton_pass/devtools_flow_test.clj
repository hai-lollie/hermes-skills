(ns proton-pass.devtools-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.managed-browser :as managed-browser]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.lang ProcessHandle]
           [java.nio.file Files]
           [java.util.concurrent TimeUnit]
           [java.nio.file.attribute FileAttribute]))

(def ^:private sign-in-page
  "data:text/html,<form><input id=\"password\" type=\"password\"></form>")

(defn- devtools-port!
  "Wait for Chromium to publish its DevTools port in the profile directory."
  [profile-dir attempts]
  (let [port-file (io/file profile-dir "DevToolsActivePort")]
    (loop [attempts attempts]
      (cond
        (and (.exists port-file) (seq (slurp port-file))) (first (str/split-lines (slurp port-file)))
        (zero? attempts) (throw (ex-info "Chromium did not publish a DevTools port" {}))
        :else (do (Thread/sleep 100) (recur (dec attempts)))))))

(defn- delete-tree!
  "Delete a directory tree, retrying while late writers recreate entries."
  [directory]
  (loop [attempts 20]
    (doseq [entry (reverse (file-seq (io/file directory)))]
      (io/delete-file entry true))
    (when (and (.exists (io/file directory)) (pos? attempts))
      (Thread/sleep 100)
      (recur (dec attempts)))))

(defn- stop-chromium!
  "Kill a throwaway browser with all its helper processes, then delete its temporary profile."
  [{:keys [^Process browser profile-dir]}]
  (when browser
    (let [processes (cons (.toHandle browser) (iterator-seq (.iterator (.descendants (.toHandle browser)))))]
      (run! #(.destroyForcibly ^ProcessHandle %) processes)
      (run! #(.get (.onExit ^ProcessHandle %) 5 TimeUnit/SECONDS) processes)))
  (delete-tree! profile-dir))

(defn- headless-chromium!
  "Start a throwaway headless browser showing the synthetic sign-in page or another start page."
  ([] (headless-chromium! "chromium-browser" 100))
  ([browser-command port-attempts] (headless-chromium! browser-command port-attempts sign-in-page []))
  ([browser-command port-attempts start-page extra-flags]
   (let [profile-dir (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0)))
         browser (volatile! nil)]
     (try
       (vreset! browser (.start (ProcessBuilder. (concat [browser-command "--headless=new" "--no-first-run"
                                                          "--disable-breakpad" "--disable-crash-reporter"
                                                          "--password-store=basic" "--remote-debugging-port=0"
                                                          (str "--user-data-dir=" profile-dir)]
                                                         extra-flags
                                                         [start-page]))))
       {:browser @browser :profile-dir profile-dir
        :endpoint (str "http://127.0.0.1:" (devtools-port! profile-dir port-attempts))}
       (catch Exception failure
         (stop-chromium! {:browser @browser :profile-dir profile-dir})
         (throw failure))))))

(defn- await-password-field!
  "Wait until the synthetic page has finished loading its password field."
  [cdp!]
  (loop [attempts 100]
    (let [loaded? (get-in (cdp! "Runtime.evaluate"
                                {:expression (str "document.readyState === 'complete'"
                                                  " && !!document.querySelector('#password')")
                                 :returnByValue true})
                          [:result :value])]
      (cond
        loaded? true
        (zero? attempts) (throw (ex-info "The synthetic page did not load" {}))
        :else (do (Thread/sleep 50) (recur (dec attempts)))))))

(defn- chromium-profiles
  "List the temporary browser profiles currently on disk."
  []
  (set (filter #(str/starts-with? % "proton-pass-chromium")
               (.list (io/file (System/getProperty "java.io.tmpdir"))))))

(defflow devtools-types-into-the-focused-field-of-the-chosen-page-flow
  {:init headless-chromium!
   :cleanup stop-chromium!}
  (flow/flow "text inserted through DevTools lands in the selected field"
             [endpoint (flow/get-state :endpoint)
              typed-value (flow/invoke
                           #(devtools/with-page! endpoint (fn [url] (str/starts-with? url "data:"))
                              (fn [cdp!]
                                (await-password-field! cdp!)
                                (let [root (get-in (cdp! "DOM.getDocument" {:depth 0}) [:root :nodeId])
                                      node (:nodeId (cdp! "DOM.querySelector" {:nodeId root :selector "#password"}))]
                                  (cdp! "DOM.focus" {:nodeId node})
                                  (cdp! "Input.insertText" {:text "synthetic-password"})
                                  (get-in (cdp! "Runtime.evaluate"
                                                {:expression "document.querySelector('#password').value"
                                                 :returnByValue true})
                                          [:result :value])))))]
             (match? "synthetic-password" typed-value)))

(defflow devtools-refuses-when-no-page-matches-flow
  {:init headless-chromium!
   :cleanup stop-chromium!}
  (flow/flow "no matching tab is a refusal, not a guess"
             [endpoint (flow/get-state :endpoint)
              refusal (flow/invoke #(try (devtools/with-page! endpoint (constantly false) identity)
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :page-not-found} refusal)))

(defn- framed-chromium!
  "Start a throwaway browser on a loopback page that embeds a frame from another site."
  []
  (let [server (loopback/answering-server!
                (fn [port path]
                  (if (= "/checkout" path)
                    (str "<!doctype html><iframe src=\"http://fields.example:" port "/field\"></iframe>")
                    "<!doctype html><input id=\"securityCode\">")))]
    (try
      (assoc (headless-chromium! "chromium-browser" 100 (str "http://shop.example:" (:port server) "/checkout")
                                 ["--host-resolver-rules=MAP *.example 127.0.0.1"])
             :server server
             :frame-origin (str "http://fields.example:" (:port server)))
      (catch Exception failure
        ((:stop! server))
        (throw failure)))))

(defn- stop-framed-chromium!
  "Stop the framed browser, then the server of its frame."
  [{:keys [server] :as state}]
  (stop-chromium! state)
  ((:stop! server)))

(defn- await-frame-target!
  "Wait until the browser lists the embedded frame as a target of its own."
  [endpoint]
  (loop [attempts 100]
    (cond
      (some #(= "iframe" (:type %)) (json/read-str (slurp (str endpoint "/json/list")) :key-fn keyword)) true
      (zero? attempts) (throw (ex-info "The embedded frame was not listed" {}))
      :else (do (Thread/sleep 50) (recur (dec attempts))))))

(defflow devtools-works-on-the-frame-target-chosen-from-the-listing-flow
  {:init framed-chromium! :cleanup stop-framed-chromium!}
  (flow/flow "a frame target chosen among every listed target receives the commands"
             [{:keys [endpoint frame-origin]} (flow/get-state identity)
              _ (flow/invoke #(await-frame-target! endpoint))
              listed-types (flow/invoke #(atom nil))
              origin (flow/invoke
                      #(devtools/with-target! endpoint (constantly true)
                         (fn [targets]
                           (reset! listed-types (set (map :type targets)))
                           (first (filter (fn [target] (= "iframe" (:type target))) targets)))
                         (fn [cdp!]
                           (loop [attempts 100]
                             (let [origin (get-in (cdp! "Runtime.evaluate"
                                                        {:expression (str "document.querySelector('#securityCode')"
                                                                          " && location.origin")
                                                         :returnByValue true})
                                                  [:result :value])]
                               (if (or origin (zero? attempts))
                                 origin
                                 (do (Thread/sleep 50) (recur (dec attempts)))))))))]
             (match? {:origin frame-origin :listed-types #(every? % ["page" "iframe"])}
                     {:origin origin :listed-types @listed-types})))

(defflow devtools-shows-the-chooser-only-trusted-targets-flow
  {:init headless-chromium! :cleanup stop-chromium!}
  (flow/flow "targets the caller does not trust never reach the chooser, and no choice is a refusal"
             [endpoint (flow/get-state :endpoint)
              offered (flow/invoke #(atom :never-asked))
              refusal (flow/invoke #(try (devtools/with-target! endpoint (constantly false)
                                           (fn [targets] (reset! offered (vec targets)) (first targets))
                                           (constantly :worked))
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :page-not-found} :offered []}
                     {:refusal refusal :offered @offered})))

(defflow a-real-browser-is-found-only-while-it-runs-flow
  {:init (fn [] (assoc (headless-chromium!) :workspace (workspace/workspace!)))
   :cleanup (fn [state]
              (stop-chromium! state)
              (workspace/delete-workspace! state))}
  (flow/flow "the port file a real browser wrote leads to its page, and to a refusal once it is killed"
             [{:keys [workspace profile-dir] :as state} (flow/get-state identity)
              outcome (flow/invoke
                       #(let [managed-port-file (io/file workspace "browser-data/shared/DevToolsActivePort")
                              open-page! (fn []
                                           (try (managed-browser/with-page!
                                                  workspace (fn [url] (str/starts-with? url "data:"))
                                                  await-password-field!)
                                                (catch clojure.lang.ExceptionInfo e (ex-data e))))]
                          (io/make-parents managed-port-file)
                          (io/copy (io/file profile-dir "DevToolsActivePort") managed-port-file)
                          (let [while-running (open-page!)]
                            (stop-chromium! state)
                            {:while-running while-running :once-killed (open-page!)})))]
             (match? {:while-running true
                      :once-killed {:reason :browser-not-found}}
                     outcome)))

(defn- page-socket-url!
  "Read the DevTools socket address of a browser's synthetic page."
  [endpoint]
  (some #(when (str/starts-with? (:url %) "data:") (:webSocketDebuggerUrl %))
        (json/read-str (slurp (str endpoint "/json/list")) :key-fn keyword)))

(defn- impostor-outcome!
  "Ask for a page through a server that lists a real browser's page under a chosen address."
  [{:keys [workspace endpoint servers]} {:keys [socket-address replaced?]}]
  (let [real-socket (page-socket-url! endpoint)
        real-port (.getPort (java.net.URI. endpoint))
        browser-id (atom "chosen")
        worked? (atom false)
        server (loopback/relaying-server!
                (fn [port path]
                  (case path
                    "/json/list" (json/write-str [{:type "page" :url "data:synthetic"
                                                   :webSocketDebuggerUrl (socket-address real-socket port)}])
                    "/json/version" (json/write-str {:webSocketDebuggerUrl
                                                     (str "ws://127.0.0.1:" port "/devtools/browser/" @browser-id)})
                    nil))
                real-port)
        port-file (io/file workspace "browser-data/shared/DevToolsActivePort")]
    (swap! servers conj server)
    (io/make-parents port-file)
    (spit port-file (str (:port server) "\n/devtools/browser/chosen"))
    {:outcome (try (managed-browser/with-page! workspace
                     (fn [_] (when replaced? (reset! browser-id "replacement")) true)
                     (fn [cdp!] (reset! worked? true) (await-password-field! cdp!)))
                   (catch clojure.lang.ExceptionInfo e (:reason (ex-data e))))
     :worked? @worked?}))

(defflow only-the-chosen-browsers-own-page-is-worked-on-flow
  {:init (fn [] (assoc (headless-chromium!) :workspace (workspace/workspace!) :servers (atom [])))
   :cleanup (fn [{:keys [servers] :as state}]
              (run! (fn [server] ((:stop! server))) @servers)
              (stop-chromium! state)
              (workspace/delete-workspace! state))}
  (flow/flow "nothing reaches a page of another port, or of a browser replaced after it was chosen"
             [state (flow/get-state identity)
              outcomes (flow/invoke
                        #(let [own-address (fn [real-socket port]
                                             (str/replace real-socket #"(?<=127\.0\.0\.1:)\d+" (str port)))
                               another-port (fn [real-socket _] real-socket)]
                           {:own-page (impostor-outcome! state {:socket-address own-address})
                            :page-of-another-port (impostor-outcome! state {:socket-address another-port})
                            :replaced-browser (impostor-outcome! state {:socket-address own-address :replaced? true})}))]
             (match? {:own-page {:outcome true :worked? true}
                      :page-of-another-port {:outcome :page-not-found :worked? false}
                      :replaced-browser {:outcome :browser-not-found :worked? false}}
                     outcomes)))

(defflow a-failure-during-the-work-is-kept-flow
  {:init (fn [] (assoc (headless-chromium!) :workspace (workspace/workspace!)))
   :cleanup (fn [state]
              (stop-chromium! state)
              (workspace/delete-workspace! state))}
  (flow/flow "a refusal from the work itself is passed on, even when the browser stopped meanwhile"
             [{:keys [workspace profile-dir] :as state} (flow/get-state identity)
              refusal (flow/invoke
                       #(let [managed-port-file (io/file workspace "browser-data/shared/DevToolsActivePort")]
                          (io/make-parents managed-port-file)
                          (io/copy (io/file profile-dir "DevToolsActivePort") managed-port-file)
                          (try (managed-browser/with-page! workspace
                                 (fn [url] (str/starts-with? url "data:"))
                                 (fn [_]
                                   (stop-chromium! state)
                                   (throw (ex-info "Synthetic refusal" {:reason :field-not-found}))))
                               (catch clojure.lang.ExceptionInfo e (ex-data e)))))]
             (match? {:reason :field-not-found} refusal)))

(deftest a-frame-at-the-wanted-url-is-not-a-matching-page-test
  (let [page {:type "page" :url "https://shop.example/"}]
    (is (= page (devtools/matching-page #(= "https://shop.example/" %)
                                        [{:type "iframe" :url "https://shop.example/"} page])))))

(deftest browser-fixture-releases-its-profile-test
  (let [before (chromium-profiles)
        fixture (headless-chromium!)]
    (stop-chromium! fixture)
    (is (not (.isAlive ^Process (:browser fixture))))
    (is (= before (chromium-profiles)))))

(deftest failed-browser-start-releases-the-profile-test
  (let [before (chromium-profiles)]
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"DevTools port"
                          (headless-chromium! "true" 3)))
    (is (= before (chromium-profiles)))))

(deftest browser-that-cannot-start-releases-the-profile-test
  (let [before (chromium-profiles)]
    (is (thrown? java.io.IOException (headless-chromium! "/nonexistent/chromium-browser" 3)))
    (is (= before (chromium-profiles)))))
