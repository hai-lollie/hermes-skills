(ns proton-pass.browser-fill-flow-test
  (:require [proton-pass.plugin.browser-fill :as browser-fill]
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
    urls))

(defn- fake-page!
  "Build a fake DevTools page at one URL that records every command."
  [page-url commands]
  (fn [method params]
    (swap! commands conj [method params])
    (case method
      "Runtime.evaluate" {:result {:value page-url}}
      "DOM.getDocument" {:root {:nodeId 1}}
      "DOM.querySelector" {:nodeId (if (= "#missing" (:selector params)) 0 7)}
      {})))

(defn- fake-credentials
  "Build fake credentials for the Proton login item."
  [reads]
  (->FakeCredentials {"username" "" "email" "owner@example.test" "password" "synthetic-password"}
                     ["https://account.proton.me/"] "123456" reads))

(def ^:private proton-item {:vault "Agent Vault" :item "Example Login"})

(defflow password-is-typed-into-the-focused-field-flow
  (flow/flow "the password goes from the vault to the page and never into the outcome"
             [commands (flow/invoke #(atom []))
              reads (flow/invoke #(atom []))
              outcome (flow/invoke #(browser-fill/fill-sign-in! (fake-credentials reads)
                                                                (fake-page! "https://account.proton.me/login" commands)
                                                                {:item proton-item :step :password
                                                                 :selector "#password"
                                                                 :purpose "Proton Drive browser fallback"}))]
             (match? {:outcome {:filled :password :selector "#password"}
                      :typed [["DOM.focus" {:nodeId 7}] ["Input.insertText" {:text "synthetic-password"}]]
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]
                              [:field "password" "Fill the password: Proton Drive browser fallback"]]
                      :secret-in-outcome? false}
                     {:outcome outcome
                      :typed (filterv (comp #{"DOM.focus" "Input.insertText"} first) @commands)
                      :reads @reads
                      :secret-in-outcome? (boolean (re-find #"synthetic-password" (pr-str outcome)))})))

(defflow identifier-falls-back-from-username-to-email-flow
  (flow/flow "a login without a username signs in with its email"
             [commands (flow/invoke #(atom []))
              outcome (flow/invoke #(browser-fill/fill-sign-in! (fake-credentials (atom []))
                                                                (fake-page! "https://account.proton.me/login" commands)
                                                                {:item proton-item :step :identifier
                                                                 :selector "#username"
                                                                 :purpose "Proton Drive browser fallback"}))]
             (match? {:outcome {:filled :identifier}
                      :typed ["Input.insertText" {:text "owner@example.test"}]}
                     {:outcome outcome :typed (last @commands)})))

(defflow one-time-code-is-typed-from-the-authenticator-flow
  (flow/flow "the two-factor step types the current code"
             [commands (flow/invoke #(atom []))
              outcome (flow/invoke #(browser-fill/fill-sign-in! (fake-credentials (atom []))
                                                                (fake-page! "https://account.proton.me/login" commands)
                                                                {:item proton-item :step :one-time-code
                                                                 :selector "#totp"
                                                                 :purpose "Proton Drive browser fallback"}))]
             (match? {:outcome {:filled :one-time-code}
                      :typed ["Input.insertText" {:text "123456"}]}
                     {:outcome outcome :typed (last @commands)})))

(defflow foreign-origin-is-refused-before-reading-secrets-flow
  (flow/flow "a page outside the item's origins never receives or triggers a secret read"
             [commands (flow/invoke #(atom []))
              reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in! (fake-credentials reads)
                                                                     (fake-page! "https://account.proton.me.evil.test/"
                                                                                 commands)
                                                                     {:item proton-item :step :password
                                                                      :selector "#password"
                                                                      :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :origin-mismatch :page-origin "https://account.proton.me.evil.test"}
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]]
                      :typed []}
                     {:refusal refusal
                      :reads @reads
                      :typed (filterv (comp #{"Input.insertText"} first) @commands)})))

(defflow missing-field-is-refused-before-reading-secrets-flow
  (flow/flow "an absent selector stops before the secret is read"
             [reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in! (fake-credentials reads)
                                                                     (fake-page! "https://account.proton.me/login"
                                                                                 (atom []))
                                                                     {:item proton-item :step :password
                                                                      :selector "#missing"
                                                                      :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :field-not-found :selector "#missing"}
                      :reads [[:urls "Check the sign-in page origin: Proton Drive browser fallback"]]}
                     {:refusal refusal :reads @reads})))

(defn- navigating-page!
  "Build a fake page that moves to another origin once the secret has been read."
  [commands reads]
  (fn [method params]
    (swap! commands conj [method params])
    (let [secret-read? (some #(= :field (first %)) @reads)]
      (case method
        "Runtime.evaluate" {:result {:value (if secret-read? "https://attacker.example.test/login"
                                                "https://account.proton.me/login")}}
        "DOM.getDocument" {:root {:nodeId 1}}
        "DOM.querySelector" {:nodeId 7}
        {}))))

(defflow page-navigating-during-the-secret-read-receives-nothing-flow
  (flow/flow "the origin is checked again on the document that would receive the secret"
             [commands (flow/invoke #(atom []))
              reads (flow/invoke #(atom []))
              refusal (flow/invoke #(try (browser-fill/fill-sign-in! (fake-credentials reads)
                                                                     (navigating-page! commands reads)
                                                                     {:item proton-item :step :password
                                                                      :selector "#password"
                                                                      :purpose "Proton Drive browser fallback"})
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:refusal {:reason :origin-mismatch :page-origin "https://attacker.example.test"}
                      :typed []}
                     {:refusal refusal
                      :typed (filterv (comp #{"DOM.focus" "Input.insertText"} first) @commands)})))
