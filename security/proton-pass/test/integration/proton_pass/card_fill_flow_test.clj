(ns proton-pass.card-fill-flow-test
  (:require [proton-pass.plugin.card-fill :as card-fill]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(defrecord CardCredentials [card reads]
  pass-cli/Credentials
  (field! [_ _item-field _reason] (throw (ex-info "Only the card may be read" {})))
  (one-time-code! [_ _item _reason] (throw (ex-info "Only the card may be read" {})))
  (login-urls! [_ _item _reason] (throw (ex-info "Only the card may be read" {})))
  (card! [_ item reason]
    (swap! reads conj [:card item reason])
    card))

(def ^:private checkout-page
  {:id "PAGE-1" :type "page" :url "https://shop.example/checkout"
   :webSocketDebuggerUrl "ws://127.0.0.1:9222/devtools/page/PAGE-1"})

(def ^:private card-field
  {:id "FRAME-1" :type "iframe" :url "https://fields.example/secure?form=1" :parentId "PAGE-1"
   :webSocketDebuggerUrl "ws://127.0.0.1:9222/devtools/page/FRAME-1"})

(def ^:private request
  {:vault "Agent Vault" :item "Example Card" :card-ending "1111"
   :page-origins ["https://shop.example"] :field-origin "https://fields.example"
   :selector "#securityCode" :purpose "Pay for the order"})

(def ^:private saved-card {:ending "1111" :security-code "123"})

(defn- origin-of
  "Return the browser origin of a synthetic frame URL."
  [url]
  (let [uri (java.net.URI. url)]
    (str (.getScheme uri) "://" (.getHost uri))))

(defn- fake-frame
  "Build a fake DevTools card field frame under ancestor pages; insertions land in `inserted`."
  [{:keys [url]} {:keys [navigate-after-read opaque? opaque-after-read? ancestors ancestors-after-read]
                  :or {ancestors ["https://shop.example"]}} reads inserted]
  (fn [method params]
    (let [read? (seq @reads)
          current-url (if (and navigate-after-read read?) navigate-after-read url)
          opaque-now? (or opaque? (and opaque-after-read? read?))
          current-ancestors (if (and ancestors-after-read read?) ancestors-after-read ancestors)]
      (case method
        "Page.getFrameTree" {:frameTree {:frame {:id "card-frame" :url current-url
                                                 :securityOrigin (if opaque-now? "://" (origin-of current-url))}}}
        "Page.createIsolatedWorld" {:executionContextId 100}
        "Runtime.evaluate" {:result {:objectId "document-0"}}
        "DOM.getDocument" {:root {:nodeId 1}}
        "DOM.querySelector" {:nodeId (if (= "#securityCode" (:selector params)) 7 0)}
        "Runtime.callFunctionOn"
        (let [[origins parent-origins selector secret] (map :value (:arguments params))
              foreign (if (seq current-ancestors)
                        (some #(when-not (some #{%} parent-origins) {:origin %}) current-ancestors)
                        {:origin nil})]
          (cond
            (empty? (:arguments params)) {:result (if (:returnByValue params)
                                                    {:value current-ancestors}
                                                    {:type "object" :objectId "ancestor-list"})}
            (not (some #{(origin-of current-url)} origins))
            {:result {:value {:status "origin-mismatch" :origin (origin-of current-url)}}}
            opaque-now? {:result {:value {:status "origin-mismatch" :origin "null"}}}
            (and (some? parent-origins) (some? foreign))
            {:result {:value {:status "parent-origin-mismatch" :origin (:origin foreign)}}}
            :else (do (swap! inserted conj [selector secret])
                      {:result {:value {:status "filled"}}})))))))

(defn- card-fill-attempt
  "Fill the card code over a fake listing and report outcome, reads, insertions and the chosen target."
  [{:keys [targets card overrides] :or {targets [checkout-page card-field] card saved-card} :as situation}]
  (let [reads (atom [])
        inserted (atom [])
        chosen (atom :never-asked)
        with-target! (fn [choose-target work]
                       (reset! chosen :listed)
                       (let [target (choose-target targets)]
                         (reset! chosen (:id target))
                         (work (fake-frame target situation reads inserted))))
        outcome (try (card-fill/fill-card-code! (->CardCredentials card reads) {:with-target! with-target!}
                                                (merge request overrides))
                     (catch clojure.lang.ExceptionInfo e {:refusal (ex-data e) :message (ex-message e)}))]
    {:outcome outcome :reads @reads :inserted @inserted :chosen @chosen
     :code-leaked? (boolean (re-find #"123" (pr-str outcome)))}))

(defflow the-code-goes-into-the-one-card-field-of-the-checkout-flow
  (flow/flow "the expected card's code is read with the purpose and lands only in the checkout's card field"
             [attempt (flow/invoke #(card-fill-attempt {}))]
             (match? {:outcome {:filled :card-code :card-ending "1111"}
                      :chosen "FRAME-1"
                      :reads [[:card {:vault "Agent Vault" :item "Example Card"}
                               "Fill the card security code: Pay for the order"]]
                      :inserted [["#securityCode" "123"]]
                      :code-leaked? false}
                     attempt)))

(defflow a-checkout-without-exactly-one-card-field-reads-nothing-flow
  (flow/flow "no card field, or two of them, is refused before the card is read"
             [attempts (flow/invoke #(hash-map :none (card-fill-attempt {:targets [checkout-page]})
                                               :two (card-fill-attempt
                                                     {:targets [checkout-page card-field
                                                                (assoc card-field :id "FRAME-2")]})))]
             (match? {:none {:outcome {:refusal {:reason :card-field-not-found :found 0}} :reads [] :inserted []}
                      :two {:outcome {:refusal {:reason :card-field-not-found :found 2}} :reads [] :inserted []}}
                     attempts)))

(defflow another-card-is-refused-without-revealing-its-code-flow
  (flow/flow "a card ending in other digits is refused and its code is neither inserted nor reported"
             [attempt (flow/invoke #(card-fill-attempt {:card {:ending "2222" :security-code "123"}}))]
             (match? {:outcome {:refusal {:reason :wrong-card}} :inserted [] :code-leaked? false}
                     attempt)))

(defflow a-card-without-a-security-code-is-refused-flow
  (flow/flow "a card item with no security code is refused instead of reported as filled"
             [attempt (flow/invoke #(card-fill-attempt {:card {:ending "1111" :security-code ""}}))]
             (match? {:outcome {:refusal {:reason :credential-missing}} :inserted []} attempt)))

(defflow a-frame-that-moves-away-while-the-card-is-read-receives-nothing-flow
  (flow/flow "the field's document is checked again in the same task that inserts the code"
             [attempt (flow/invoke #(card-fill-attempt {:navigate-after-read "https://fields.example.invalid/"}))]
             (match? {:outcome {:refusal {:reason :origin-mismatch :page-origin "https://fields.example.invalid"}}
                      :inserted []
                      :code-leaked? false}
                     attempt)))

(defflow a-sandboxed-frame-on-the-field-url-reads-nothing-flow
  (flow/flow "a frame whose document has an opaque origin is refused before the card is read, whatever its URL"
             [attempt (flow/invoke #(card-fill-attempt {:opaque? true}))]
             (match? {:outcome {:refusal {:reason :origin-mismatch :page-origin "://"}}
                      :reads []
                      :inserted []}
                     attempt)))

(defflow a-frame-whose-document-turns-opaque-while-the-card-is-read-receives-nothing-flow
  (flow/flow "the document's real origin is checked again in the same task that inserts the code"
             [attempt (flow/invoke #(card-fill-attempt {:opaque-after-read? true}))]
             (match? {:outcome {:refusal {:reason :origin-mismatch :page-origin "null"}}
                      :inserted []
                      :code-leaked? false}
                     attempt)))

(defflow a-frame-whose-parent-page-is-elsewhere-reads-nothing-flow
  (flow/flow "a card field embedded by a page on another origin is refused before the card is read"
             [attempt (flow/invoke #(card-fill-attempt {:ancestors ["https://elsewhere.example"]}))]
             (match? {:outcome {:refusal {:reason :parent-origin-mismatch :parent-origin "https://elsewhere.example"}}
                      :reads []
                      :inserted []}
                     attempt)))

(defflow a-parent-page-that-moves-away-while-the-card-is-read-receives-nothing-flow
  (flow/flow "the parent page's origin is checked again in the same task that inserts the code"
             [attempt (flow/invoke #(card-fill-attempt {:ancestors-after-read ["https://elsewhere.example"]}))]
             (match? {:outcome {:refusal {:reason :parent-origin-mismatch :parent-origin "https://elsewhere.example"}}
                      :inserted []
                      :code-leaked? false}
                     attempt)))

(defflow a-frame-under-any-page-of-another-origin-reads-nothing-flow
  (flow/flow "every ancestor must be on a checkout origin, and the first one that is not is reported"
             [attempt (flow/invoke #(card-fill-attempt {:ancestors ["https://shop.example" "https://ugc.shop.example"
                                                                    "https://shop.example"]}))]
             (match? {:outcome {:refusal {:reason :parent-origin-mismatch :parent-origin "https://ugc.shop.example"}}
                      :reads []
                      :inserted []}
                     attempt)))

(defflow a-document-without-a-parent-page-reads-nothing-flow
  (flow/flow "a card field that is not inside any page is refused before the card is read"
             [attempt (flow/invoke #(card-fill-attempt {:ancestors []}))]
             (match? {:outcome {:refusal {:reason :parent-origin-mismatch :parent-origin nil}}
                      :reads []
                      :inserted []}
                     attempt)))

(defflow a-page-of-another-origin-appearing-above-the-frame-during-the-read-receives-nothing-flow
  (flow/flow "the whole ancestor chain is checked again in the same task that inserts the code"
             [attempts (flow/invoke #(hash-map :nested (card-fill-attempt
                                                        {:ancestors-after-read ["https://shop.example"
                                                                                "https://ugc.shop.example"]})
                                               :detached (card-fill-attempt {:ancestors-after-read []})))]
             (match? {:nested {:outcome {:refusal {:reason :parent-origin-mismatch
                                                   :parent-origin "https://ugc.shop.example"}}
                               :inserted []}
                      :detached {:outcome {:refusal {:reason :parent-origin-mismatch :parent-origin nil}}
                                 :inserted []}}
                     attempts)))

(defflow a-parent-page-on-any-listed-checkout-origin-receives-the-code-flow
  (flow/flow "with several checkout origins, a parent page on one of them is enough"
             [attempt (flow/invoke #(card-fill-attempt
                                     {:overrides {:page-origins ["https://other.example" "https://shop.example"]}}))]
             (match? {:outcome {:filled :card-code :card-ending "1111"} :inserted [["#securityCode" "123"]]}
                     attempt)))

(defflow a-request-without-purpose-or-with-a-malformed-ending-touches-nothing-flow
  (flow/flow "the purpose and the card ending are checked before the browser or the vault is reached"
             [attempts (flow/invoke #(hash-map :no-purpose (card-fill-attempt {:overrides {:purpose " "}})
                                               :short-ending (card-fill-attempt {:overrides {:card-ending "111"}})
                                               :number-ending (card-fill-attempt {:overrides {:card-ending 1111}})))]
             (match? {:no-purpose {:outcome {:refusal {:reason :missing-access-reason}} :chosen :never-asked :reads []}
                      :short-ending {:outcome {:refusal {:reason :invalid-card-ending}} :chosen :never-asked :reads []}
                      :number-ending {:outcome {:refusal {:reason :invalid-card-ending}} :chosen :never-asked
                                      :reads []}}
                     attempts)))

(defflow a-request-without-a-usable-origin-touches-nothing-flow
  (flow/flow "the field origin and every checkout origin are checked before the browser or the vault is reached"
             [attempts (flow/invoke
                        #(update-vals {:no-field-origin {:field-origin nil}
                                       :field-origin-without-scheme {:field-origin "fields.example"}
                                       :no-checkout-origin {:page-origins []}
                                       :absent-checkout-origins {:page-origins nil}
                                       :one-checkout-origin-missing {:page-origins ["https://shop.example" nil]}
                                       :checkout-origin-not-in-a-list {:page-origins "https://shop.example"}
                                       :checkout-origins-as-a-number {:page-origins 7}}
                                      (fn [overrides] (card-fill-attempt {:overrides overrides}))))]
             (match? (update-vals {:no-field-origin :field-origin
                                   :field-origin-without-scheme :field-origin
                                   :no-checkout-origin :page-origins
                                   :absent-checkout-origins :page-origins
                                   :one-checkout-origin-missing :page-origins
                                   :checkout-origin-not-in-a-list :page-origins
                                   :checkout-origins-as-a-number :page-origins}
                                  (fn [field] {:outcome {:refusal {:reason :invalid-origin :field field}}
                                               :chosen :never-asked :reads []}))
                     attempts)))
