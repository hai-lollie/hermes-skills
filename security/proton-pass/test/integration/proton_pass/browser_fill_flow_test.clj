(ns proton-pass.browser-fill-flow-test
  (:require [matcher-combinators.matchers :as m]
            [proton-pass.plugin.browser-fill :as browser-fill]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(defrecord FakeCredentials [fields urls code reads]
  pass-cli/Credentials
  (field! [_ {:keys [field]} reason]
    (swap! reads conj [:field field reason])
    (get fields field))
  (one-time-code! [_ _item reason]
    (swap! reads conj [:one-time-code reason])
    code)
  (login-urls! [_ _item reason]
    (swap! reads conj [:urls reason])
    urls)
  (card! [_ _item reason]
    (swap! reads conj [:card reason])
    nil))

(defn- origin-of
  "Return the browser origin of a synthetic page URL."
  [url]
  (let [uri (java.net.URI. url)]
    (str (.getScheme uri) "://" (.getHost uri))))

(defn- fake-page!
  "Build a fake DevTools page with an isolated world and navigation; insertions land in `inserted`."
  [{:keys [url security-origin fields navigate-after-secret-read navigate-after-document-handle]} reads inserted]
  (let [current-url (atom url)
        document-version (atom 0)]
    (fn [method params]
      (when (and navigate-after-secret-read (some #(#{:field :one-time-code} (first %)) @reads))
        (reset! current-url navigate-after-secret-read))
      (case method
        "Page.getFrameTree" {:frameTree {:frame {:id "main-frame" :url @current-url
                                                 :securityOrigin (or security-origin (origin-of @current-url))}}}
        "Page.createIsolatedWorld" {:executionContextId (+ 100 @document-version)}
        "Runtime.evaluate" (if (and (= "document" (:expression params))
                                    (= (+ 100 @document-version) (:contextId params)))
                             (let [handle (str "document-" @document-version)]
                               (when navigate-after-document-handle
                                 (reset! current-url navigate-after-document-handle)
                                 (swap! document-version inc))
                               {:result {:objectId handle}})
                             (throw (ex-info "Only the isolated world may touch the document" {:params params})))
        "DOM.getDocument" {:root {:nodeId 1}}
        "DOM.querySelector" {:nodeId (if (contains? fields (:selector params)) 7 0)}
        "Runtime.callFunctionOn"
        (let [[origins _parent-origins selector secret] (map :value (:arguments params))]
          (cond
            (not= (:objectId params) (str "document-" @document-version))
            (throw (ex-info "DevTools command failed" {:reason :devtools-error :method method}))
            (not (some #{(origin-of @current-url)} origins))
            {:result {:value {:status "origin-mismatch" :origin (origin-of @current-url)}}}
            (not (contains? fields selector))
            {:result {:value {:status "field-not-found"}}}
            :else (do (swap! inserted conj [selector secret])
                      {:result {:value {:status "filled"}}})))))))

(defn- fake-credentials
  "Build fake credentials for the synthetic login item."
  [reads]
  (->FakeCredentials {"username" "" "email" "owner@example.test" "password" "synthetic-password"}
                     ["https://account.proton.me/"] "123456" reads))

(def ^:private login-item {:vault "Agent Vault" :item "Example Login"})

(def ^:private sign-in-page {:url "https://account.proton.me/login" :fields #{"#username" "#password" "#totp"}})

(defn- fill-attempt
  "Fill one step on a fake page and report the outcome or refusal, reads and insertions."
  [page step selector]
  (let [reads (atom [])
        inserted (atom [])
        outcome (try (browser-fill/fill-sign-in! (fake-credentials reads) (fake-page! page reads inserted)
                                                 {:item login-item :step step :selector selector
                                                  :purpose "Proton Drive browser fallback"})
                     (catch clojure.lang.ExceptionInfo e {:refusal (ex-data e)}))]
    {:outcome outcome :reads @reads :inserted @inserted}))

(defflow password-is-inserted-into-the-checked-document-flow
  (flow/flow "the password goes from the vault to the page and never into the outcome"
             [attempt (flow/invoke #(fill-attempt sign-in-page :password "#password"))]
             (match? {:outcome {:filled :password :selector "#password"}
                      :inserted [["#password" "synthetic-password"]]
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]
                              [:field "password" "Fill the password: Proton Drive browser fallback"]]
                      :secret-in-outcome? false}
                     (assoc attempt :secret-in-outcome?
                            (boolean (re-find #"synthetic-password" (pr-str (:outcome attempt))))))))

(defflow identifier-falls-back-from-username-to-email-flow
  (flow/flow "a login without a username signs in with its email"
             [attempt (flow/invoke #(fill-attempt sign-in-page :identifier "#username"))]
             (match? {:outcome {:filled :identifier} :inserted [["#username" "owner@example.test"]]} attempt)))

(defflow one-time-code-is-inserted-from-the-authenticator-flow
  (flow/flow "the two-factor step inserts the current code"
             [attempt (flow/invoke #(fill-attempt sign-in-page :one-time-code "#totp"))]
             (match? {:outcome {:filled :one-time-code} :inserted [["#totp" "123456"]]} attempt)))

(defflow foreign-origin-is-refused-before-reading-secrets-flow
  (flow/flow "a page outside the item's origins never receives or triggers a secret read"
             [attempt (flow/invoke #(fill-attempt (assoc sign-in-page :url "https://account.proton.me.evil.test/")
                                                  :password "#password"))]
             (match? {:outcome {:refusal {:reason :origin-mismatch
                                          :page-origin "https://account.proton.me.evil.test"}}
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]]
                      :inserted []}
                     attempt)))

(defflow document-with-another-real-origin-is-refused-before-reading-secrets-flow
  (flow/flow "the browser's own record of the document origin must match too, not only the URL"
             [attempts (flow/invoke #(hash-map :sandboxed (fill-attempt (assoc sign-in-page :security-origin "://")
                                                                        :password "#password")
                                               :blank-on-the-item-origin
                                               (fill-attempt (assoc sign-in-page :url "about:blank"
                                                                    :security-origin "https://account.proton.me")
                                                             :password "#password")))]
             (match? {:sandboxed {:outcome {:refusal {:reason :origin-mismatch :page-origin "://"}}
                                  :reads [[:urls string?]] :inserted []}
                      :blank-on-the-item-origin {:outcome {:refusal {:reason :origin-mismatch :page-origin nil}}
                                                 :reads [[:urls string?]] :inserted []}}
                     attempts)))

(defflow missing-field-is-refused-before-reading-secrets-flow
  (flow/flow "an absent selector stops before the secret is read"
             [attempt (flow/invoke #(fill-attempt sign-in-page :password "#missing"))]
             (match? {:outcome {:refusal {:reason :field-not-found :selector "#missing"}}
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]]
                      :inserted []}
                     attempt)))

(defflow page-navigating-during-the-secret-read-receives-nothing-flow
  (flow/flow "the insertion checks the origin of the document that would receive the secret"
             [attempt (flow/invoke #(fill-attempt (assoc sign-in-page :navigate-after-secret-read
                                                         "https://attacker.example.test/login")
                                                  :password "#password"))]
             (match? {:outcome {:refusal {:reason :origin-mismatch :page-origin "https://attacker.example.test"}}
                      :inserted []}
                     attempt)))

(defflow document-replaced-after-its-handle-was-taken-receives-nothing-flow
  (flow/flow "a navigation between taking the document handle and inserting voids the handle"
             [attempt (flow/invoke #(fill-attempt (assoc sign-in-page :navigate-after-document-handle
                                                         "https://attacker.example.test/login")
                                                  :password "#password"))]
             (match? {:outcome {:refusal {:reason :devtools-error}}
                      :inserted []}
                     attempt)))

(defflow missing-purpose-is-refused-before-any-read-flow
  (flow/flow "a fill without a purpose never reaches Proton Pass"
             [reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in!
                                          (fake-credentials reads)
                                          (fake-page! sign-in-page reads (atom []))
                                          {:item login-item :step :password :selector "#password"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :missing-access-reason} :reads []}
                     {:refusal refusal :reads @reads})))

(defflow missing-credential-value-is-refused-before-insertion-flow
  (flow/flow "a login without the requested value is refused instead of reported as filled"
             [reads (flow/invoke #(atom []))
              inserted (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in!
                                          (->FakeCredentials {} ["https://account.proton.me/"] nil reads)
                                          (fake-page! sign-in-page reads inserted)
                                          {:item login-item :step :password :selector "#password"
                                           :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :credential-missing :step :password} :inserted []}
                     {:refusal refusal :inserted @inserted})))

(defflow field-that-cannot-take-focus-is-refused-flow
  (flow/flow "the page reporting that focus did not reach the field is a refusal"
             [reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in!
                                          (fake-credentials reads)
                                          (let [page (fake-page! sign-in-page reads (atom []))]
                                            (fn [method params]
                                              (if (= "Runtime.callFunctionOn" method)
                                                {:result {:value {:status "focus-failed"}}}
                                                (page method params))))
                                          {:item login-item :step :password :selector "#password"
                                           :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :focus-failed :selector "#password"} refusal)))

(defflow whitespace-password-is-inserted-unchanged-flow
  (flow/flow "a password made of spaces is a real value, not a missing one"
             [reads (flow/invoke #(atom []))
              inserted (flow/invoke #(atom []))
              outcome (flow/invoke #(browser-fill/fill-sign-in!
                                     (->FakeCredentials {"password" "   "} ["https://account.proton.me/"] nil reads)
                                     (fake-page! sign-in-page reads inserted)
                                     {:item login-item :step :password :selector "#password"
                                      :purpose "Proton Drive browser fallback"}))]
             (match? {:outcome {:filled :password} :inserted [["#password" "   "]]}
                     {:outcome outcome :inserted @inserted})))

(defflow field-lookup-without-a-node-is-refused-before-reading-secrets-flow
  (flow/flow "a DevTools lookup that returns no node id counts as a missing field"
             [reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in!
                                          (fake-credentials reads)
                                          (let [page (fake-page! sign-in-page reads (atom []))]
                                            (fn [method params]
                                              (if (= "DOM.querySelector" method) {} (page method params))))
                                          {:item login-item :step :password :selector "#password"
                                           :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :field-not-found} :reads [[:urls string?]]}
                     {:refusal refusal :reads @reads})))

(defn- www-variant-attempt
  "Fill the password of an item saved for a site under origin rules; report what was read, typed and checked."
  [{:keys [origin-rules item-urls page-url security-origin]
    :or {item-urls ["https://example.com/login" "https://shop.example/"]}
    :as attempt}]
  (let [reads (atom [])
        inserted (atom [])
        devtools-calls (atom [])
        origins-checked-in-document (atom nil)
        page (fake-page! {:url page-url :security-origin security-origin :fields #{"#password"}} reads inserted)
        outcome (try (browser-fill/fill-sign-in!
                      (->FakeCredentials {"password" "synthetic-password"} item-urls nil reads)
                      (fn [method params]
                        (swap! devtools-calls conj method)
                        (when (= "Runtime.callFunctionOn" method)
                          (reset! origins-checked-in-document (:value (first (:arguments params)))))
                        (page method params))
                      (cond-> {:item login-item :step :password :selector "#password" :purpose "Sign in to the shop"}
                        (contains? attempt :origin-rules) (assoc :origin-rules origin-rules)))
                     (catch clojure.lang.ExceptionInfo e {:refusal (ex-data e)}))]
    {:outcome outcome :reads (mapv first @reads) :inserted @inserted :devtools-calls @devtools-calls
     :origins-checked-in-document @origins-checked-in-document}))

(defflow a-www-page-reads-no-secret-of-an-item-saved-without-www-while-the-variant-is-off-flow
  (flow/flow "with the origin rule absent or off, the www host of the item's site is a foreign origin"
             [attempts (flow/invoke
                        #(hash-map :absent (www-variant-attempt {:page-url "https://www.example.com/login"})
                                   :off (www-variant-attempt {:origin-rules {:www-variant false}
                                                              :page-url "https://www.example.com/login"})))
              :let [refused {:outcome {:refusal {:reason :origin-mismatch :page-origin "https://www.example.com"}}
                             :reads [:urls] :inserted []}]]
             (match? {:absent refused :off refused} attempts)))

(defflow the-document-check-is-handed-only-the-items-own-origins-while-the-variant-is-off-flow
  (flow/flow "with the origin rule off, a fill on the item's own origin lists no www variant to the document"
             [attempt (flow/invoke #(www-variant-attempt {:origin-rules {:www-variant false}
                                                          :page-url "https://shop.example/login"}))]
             (match? {:outcome {:filled :password}
                      :origins-checked-in-document ["https://example.com" "https://shop.example"]}
                     attempt)))

(defflow with-the-www-variant-on-the-secret-is-typed-on-the-items-site-with-or-without-www-flow
  (flow/flow "the page URL, the document's real origin and the in-document check all accept the www variant"
             [attempts (flow/invoke
                        #(hash-map :www-added (www-variant-attempt {:origin-rules {:www-variant true}
                                                                    :page-url "https://www.shop.example/login"})
                                   :www-removed (www-variant-attempt {:origin-rules {:www-variant true}
                                                                      :item-urls ["https://www.example.com/"]
                                                                      :page-url "https://example.com/login"})))
              :let [filled {:outcome {:filled :password :selector "#password"}
                            :reads [:urls :field]
                            :inserted [["#password" "synthetic-password"]]}]]
             (match? {:www-added (assoc filled :origins-checked-in-document
                                        ["https://example.com" "https://shop.example"
                                         "https://www.example.com" "https://www.shop.example"])
                      :www-removed (assoc filled :origins-checked-in-document
                                          ["https://www.example.com" "https://example.com"])}
                     attempts)))

(defflow with-the-www-variant-on-another-subdomain-scheme-or-port-still-reads-no-secret-flow
  (flow/flow "only one leading www. label is allowed; any other host, plain http or another port is refused"
             [attempts (flow/invoke
                        #(into {} (for [page-url ["https://login.example.com/login" "https://www2.example.com/login"
                                                  "https://www.www.example.com/login" "http://www.example.com/login"
                                                  "https://www.example.com:8443/login"]]
                                    [page-url (www-variant-attempt {:origin-rules {:www-variant true}
                                                                    :page-url page-url})])))
              :let [refused {:outcome {:refusal {:reason :origin-mismatch}} :reads [:urls] :inserted []}]]
             (match? {:attempts (zipmap (keys attempts) (repeat refused)) :pages-tried 5}
                     {:attempts attempts :pages-tried (count attempts)})))

(defflow with-the-www-variant-on-the-documents-real-origin-must-be-an-allowed-origin-too-flow
  (flow/flow "a www page URL is not enough: the browser's own record of the document origin is checked as well"
             [attempts (flow/invoke
                        #(into {} (for [security-origin ["https://login.example.com" "://" "http://www.example.com"]]
                                    [security-origin
                                     (www-variant-attempt {:origin-rules {:www-variant true}
                                                           :page-url "https://www.example.com/login"
                                                           :security-origin security-origin})])))
              :let [refused (fn [security-origin]
                              {:outcome {:refusal {:reason :origin-mismatch :page-origin security-origin}}
                               :reads [:urls] :inserted []})]]
             (match? {"https://login.example.com" (refused "https://login.example.com")
                      "://" (refused "://")
                      "http://www.example.com" (refused "http://www.example.com")}
                     attempts)))

(defflow malformed-origin-rules-refuse-the-sign-in-fill-before-the-item-or-the-page-is-touched-flow
  (flow/flow "origin rules that are not a map, or a www variant that is not a boolean, read nothing and send nothing"
             [attempts (flow/invoke
                        #(mapv (fn [malformed]
                                 (www-variant-attempt {:origin-rules malformed :page-url "https://example.com/login"}))
                               [nil "on" [:www-variant true] {:www-variant "true"} {:www-variant 1}
                                {:www-variant :yes} {:www-variant nil}]))
              :let [refused {:outcome {:refusal (m/equals {:reason :invalid-setting :setting :origin-rules})}
                             :reads [] :inserted [] :devtools-calls []}]]
             (match? (vec (repeat 7 refused)) attempts)))

(defflow origin-rules-without-a-www-variant-keep-the-exact-origin-check-flow
  (flow/flow "an empty rule map is valid: the item's own origin is filled and its www host is refused"
             [attempts (flow/invoke
                        #(hash-map :own-origin (www-variant-attempt {:origin-rules {}
                                                                     :page-url "https://example.com/login"})
                                   :www-host (www-variant-attempt {:origin-rules {}
                                                                   :page-url "https://www.example.com/login"})))]
             (match? {:own-origin {:outcome {:filled :password} :reads [:urls :field]}
                      :www-host {:outcome {:refusal {:reason :origin-mismatch}} :reads [:urls] :inserted []}}
                     attempts)))

(def ^:private card-field-page {:url "https://fields.example/secure?form=1" :fields #{"#securityCode"}})

(defn- secret-fill-attempt
  "Fill a secret read by a recording thunk into a fake page and report outcome, reads and insertions."
  [page selector]
  (let [reads (atom [])
        inserted (atom [])
        outcome (try (browser-fill/fill-secret! (fake-page! page reads inserted)
                                                {:origins ["https://fields.example"] :selector selector}
                                                #(do (swap! reads conj [:field "security code"]) "123"))
                     (catch clojure.lang.ExceptionInfo e {:refusal (ex-data e)}))]
    {:outcome outcome :reads @reads :inserted @inserted}))

(defflow a-secret-is-read-only-for-a-checked-document-and-field-flow
  (flow/flow "the secret is read after the origin and field checks and lands in the checked field"
             [attempt (flow/invoke #(secret-fill-attempt card-field-page "#securityCode"))]
             (match? {:outcome true
                      :reads [[:field "security code"]]
                      :inserted [["#securityCode" "123"]]}
                     attempt)))

(defflow a-foreign-document-or-missing-field-never-reads-the-secret-flow
  (flow/flow "a document on another origin, or without the field, is refused before the secret is read"
             [attempts (flow/invoke #(hash-map :foreign (secret-fill-attempt
                                                         (assoc card-field-page :url "https://fields.example.invalid/")
                                                         "#securityCode")
                                               :missing-field (secret-fill-attempt card-field-page "#missing")))]
             (match? {:foreign {:outcome {:refusal {:reason :origin-mismatch
                                                    :page-origin "https://fields.example.invalid"}}
                                :reads [] :inserted []}
                      :missing-field {:outcome {:refusal {:reason :field-not-found :selector "#missing"}}
                                      :reads [] :inserted []}}
                     attempts)))
