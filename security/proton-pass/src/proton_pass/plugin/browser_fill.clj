(ns proton-pass.plugin.browser-fill
  (:require [clojure.string :as str]
            [proton-pass.logic.access :as access]
            [proton-pass.plugin.pass-cli :as pass-cli]))

(def ^:private purpose-max-length
  "Purpose budget that keeps every prefixed audit reason within pass-cli's 300 characters."
  200)

(def ^:private step-labels
  {:identifier "Fill the sign-in identifier"
   :password "Fill the password"
   :one-time-code "Fill the one-time code"})

(def ^:private isolated-world-name "proton-pass-fill")

(defn- main-frame!
  "Read the main frame's id, URL and real origin from the browser, not from page scripts."
  [cdp!]
  (get-in (cdp! "Page.getFrameTree" {}) [:frameTree :frame]))

(defn- field-node!
  "Find the node id of the first element matching a CSS selector, refusing absent fields."
  [cdp! selector]
  (let [root (get-in (cdp! "DOM.getDocument" {}) [:root :nodeId])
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
  "Isolated-world function on one document object: check its origins, then insert into the field."
  (str "function (origins, parentOrigins, selector, secret) {"
       "  if (!origins.includes(this.location.origin)) {"
       "    return {status: 'origin-mismatch', origin: this.location.origin}; }"
       "  if (!origins.includes(this.defaultView.origin)) {"
       "    return {status: 'origin-mismatch', origin: this.defaultView.origin}; }"
       "  if (parentOrigins != null) {"
       "    const ancestors = Array.from(this.location.ancestorOrigins);"
       "    const foreign = ancestors.length ? ancestors.find(a => !parentOrigins.includes(a)) : null;"
       "    if (foreign !== undefined) { return {status: 'parent-origin-mismatch', origin: foreign}; } }"
       "  const field = this.querySelector(selector);"
       "  if (!field) { return {status: 'field-not-found'}; }"
       "  field.focus();"
       "  if (this.activeElement !== field) { return {status: 'focus-failed'}; }"
       "  return {status: this.execCommand('insertText', false, secret) ? 'filled' : 'insert-failed'}; }"))

(defn- refuse-foreign-page!
  "Refuse unless the page URL and the document's real origin are both on an allowed origin."
  [cdp! urls]
  (let [{:keys [url securityOrigin]} (main-frame! cdp!)]
    (when-not (access/origin-allowed? urls url)
      (throw (ex-info "The page origin does not match the login item"
                      {:reason :origin-mismatch :page-origin (access/origin-label url)})))
    (when-not (access/origin-allowed? urls securityOrigin)
      (throw (ex-info "The page origin does not match the login item"
                      {:reason :origin-mismatch :page-origin securityOrigin})))))

(defn- isolated-document!
  "Get the current document through a fresh isolated world that page scripts cannot alter."
  [cdp!]
  (let [context-id (:executionContextId (cdp! "Page.createIsolatedWorld"
                                              {:frameId (:id (main-frame! cdp!)) :worldName isolated-world-name}))]
    (get-in (cdp! "Runtime.evaluate" {:expression "document" :contextId context-id}) [:result :objectId])))

(defn- insert-secret!
  "Check origins, then insert the secret in one isolated-world task on the current document."
  [cdp! urls parent-urls selector secret]
  (let [document-id (isolated-document! cdp!)
        {:keys [status origin]} (get-in (cdp! "Runtime.callFunctionOn"
                                              {:objectId document-id
                                               :functionDeclaration insert-into-document
                                               :arguments [{:value (vec (keep access/origin-label urls))}
                                                           {:value (some->> parent-urls (keep access/origin-label) vec)}
                                                           {:value selector}
                                                           {:value secret}]
                                               :returnByValue true})
                                        [:result :value])]
    (case status
      "filled" true
      "origin-mismatch" (throw (ex-info "The page origin does not match the login item"
                                        {:reason :origin-mismatch :page-origin origin}))
      "parent-origin-mismatch" (throw (ex-info "The field's parent page is not on an expected origin"
                                               {:reason :parent-origin-mismatch :parent-origin origin}))
      "field-not-found" (throw (ex-info "Sign-in field not found" {:reason :field-not-found :selector selector}))
      "focus-failed" (throw (ex-info "The sign-in field did not take focus" {:reason :focus-failed :selector selector}))
      (throw (ex-info "The page refused the inserted text" {:reason :insert-failed :selector selector})))))

(def ^:private parent-of-document
  "Isolated-world function on one document object: the origins of every page that embeds it."
  "function () { return Array.from(this.location.ancestorOrigins); }")

(defn- refuse-foreign-parent!
  "With parent origins given, refuse a document unless every embedding page is on them."
  [cdp! parent-urls]
  (when (some? parent-urls)
    (let [query {:objectId (isolated-document! cdp!) :functionDeclaration parent-of-document :returnByValue true}
          ancestors (get-in (cdp! "Runtime.callFunctionOn" query) [:result :value])
          allowed (set (keep access/origin-label parent-urls))]
      (when (or (empty? ancestors) (not-every? allowed ancestors))
        (throw (ex-info "The field's parent page is not on an expected origin"
                        {:reason :parent-origin-mismatch :parent-origin (first (remove allowed ancestors))}))))))

(defn- present-secret!
  "Read the step's secret, refusing when the login item has no value for it."
  [credentials item step purpose]
  (let [secret (step-secret! credentials item step (str (step-labels step) ": " purpose))]
    (when (or (nil? secret) (= "" secret))
      (throw (ex-info "The login item has no value for this sign-in step" {:reason :credential-missing :step step})))
    secret))

(defn fill-secret!
  "Read a secret only for a checked document, parent and field, then insert it there."
  [cdp! {:keys [origins parent-origins selector]} read-secret!]
  (refuse-foreign-page! cdp! origins)
  (refuse-foreign-parent! cdp! parent-origins)
  (field-node! cdp! selector)
  (insert-secret! cdp! origins parent-origins selector (read-secret!)))

(defn fill-sign-in!
  "Insert one sign-in secret into a field whose document is on an origin the item allows."
  [credentials cdp! {:keys [item step selector purpose] :as request}]
  (let [origin-rules (access/origin-rules request)
        purpose (access/access-reason purpose purpose-max-length)
        urls (pass-cli/login-urls! credentials item (str "Check the sign-in page origin: " purpose))
        origins (access/sign-in-origins origin-rules urls)]
    (fill-secret! cdp! {:origins origins :selector selector} #(present-secret! credentials item step purpose))
    {:filled step :selector selector}))
