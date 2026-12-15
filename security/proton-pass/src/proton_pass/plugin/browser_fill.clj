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

(def ^:private insert-into-document
  "Page function run on one document object: check its origin, then insert into the field."
  (str "function (origins, selector, secret) {"
       "  if (!origins.includes(this.location.origin)) {"
       "    return {status: 'origin-mismatch', origin: this.location.origin}; }"
       "  const field = this.querySelector(selector);"
       "  if (!field) { return {status: 'field-not-found'}; }"
       "  field.focus();"
       "  return {status: this.execCommand('insertText', false, secret) ? 'filled' : 'insert-failed'}; }"))

(defn- refuse-foreign-page!
  "Refuse unless the current page shares an exact origin with one of the item's URLs."
  [cdp! urls]
  (let [page-url (page-url! cdp!)]
    (when-not (access/origin-allowed? urls page-url)
      (throw (ex-info "The page origin does not match the login item"
                      {:reason :origin-mismatch :page-origin (access/origin-label page-url)})))))

(defn- insert-secret!
  "Check the origin and insert the secret in one page task bound to the current document."
  [cdp! urls selector secret]
  (let [document-id (get-in (cdp! "Runtime.evaluate" {:expression "document"}) [:result :objectId])
        {:keys [status origin]} (get-in (cdp! "Runtime.callFunctionOn"
                                              {:objectId document-id
                                               :functionDeclaration insert-into-document
                                               :arguments [{:value (vec (keep access/origin-label urls))}
                                                           {:value selector}
                                                           {:value secret}]
                                               :returnByValue true})
                                        [:result :value])]
    (case status
      "filled" true
      "origin-mismatch" (throw (ex-info "The page origin does not match the login item"
                                        {:reason :origin-mismatch :page-origin origin}))
      "field-not-found" (throw (ex-info "Sign-in field not found" {:reason :field-not-found :selector selector}))
      (throw (ex-info "The page refused the inserted text" {:reason :insert-failed :selector selector})))))

(defn fill-sign-in!
  "Insert one sign-in secret into a page field whose document still has the item's origin."
  [credentials cdp! {:keys [item step selector purpose]}]
  (let [urls (pass-cli/login-urls! credentials item (str "Check the sign-in page origin: " purpose))]
    (refuse-foreign-page! cdp! urls)
    (field-node! cdp! selector)
    (insert-secret! cdp! urls selector (step-secret! credentials item step (str (step-labels step) ": " purpose)))
    {:filled step :selector selector}))
