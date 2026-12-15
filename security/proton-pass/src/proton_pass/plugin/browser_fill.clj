(ns proton-pass.plugin.browser-fill
  (:require [clojure.string :as str]
            [proton-pass.logic.access :as access]
            [proton-pass.plugin.pass-cli :as pass-cli]))

(def ^:private step-labels
  {:identifier "Fill the sign-in identifier"
   :password "Fill the password"
   :one-time-code "Fill the one-time code"})

(defn- page-url!
  "Read the current page URL through the DevTools connection."
  [cdp!]
  (get-in (cdp! "Runtime.evaluate" {:expression "location.href" :returnByValue true}) [:result :value]))

(defn- field-node!
  "Find the node id of the first element matching a CSS selector, refusing absent fields."
  [cdp! selector]
  (let [root (get-in (cdp! "DOM.getDocument" {:depth 0}) [:root :nodeId])
        node (:nodeId (cdp! "DOM.querySelector" {:nodeId root :selector selector}))]
    (when-not (pos? (or node 0))
      (throw (ex-info "Sign-in field not found" {:reason :field-not-found :selector selector})))
    node))

(defn- step-secret!
  "Read the secret one sign-in step needs, falling back from username to email."
  [credentials item step reason]
  (case step
    :password (pass-cli/field! credentials (assoc item :field "password") reason)
    :one-time-code (pass-cli/one-time-code! credentials item reason)
    :identifier (let [username (pass-cli/field! credentials (assoc item :field "username") reason)]
                  (if (str/blank? username)
                    (pass-cli/field! credentials (assoc item :field "email") reason)
                    username))))

(defn- refuse-foreign-page!
  "Refuse unless the current page shares an exact origin with one of the item's URLs."
  [cdp! urls]
  (let [page-url (page-url! cdp!)]
    (when-not (access/origin-allowed? urls page-url)
      (throw (ex-info "The page origin does not match the login item"
                      {:reason :origin-mismatch :page-origin (access/origin-label page-url)})))))

(defn fill-sign-in!
  "Type one sign-in secret into a page field, checking the origin before and after the read."
  [credentials cdp! {:keys [item step selector purpose]}]
  (let [urls (pass-cli/login-urls! credentials item (str "Check the sign-in page origin: " purpose))]
    (refuse-foreign-page! cdp! urls)
    (field-node! cdp! selector)
    (let [secret (step-secret! credentials item step (str (step-labels step) ": " purpose))]
      (refuse-foreign-page! cdp! urls)
      (cdp! "DOM.focus" {:nodeId (field-node! cdp! selector)})
      (cdp! "Input.insertText" {:text secret})
      {:filled step :selector selector})))
