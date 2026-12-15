(ns proton-pass.devtools-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.plugin.devtools :as devtools]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private sign-in-page
  "data:text/html,<form><input id=\"password\" type=\"password\"></form>")

(defn- devtools-port!
  "Wait for Chromium to publish its DevTools port in the profile directory."
  [profile-dir]
  (let [port-file (io/file profile-dir "DevToolsActivePort")]
    (loop [attempts 100]
      (cond
        (and (.exists port-file) (seq (slurp port-file))) (first (str/split-lines (slurp port-file)))
        (zero? attempts) (throw (ex-info "Chromium did not publish a DevTools port" {}))
        :else (do (Thread/sleep 100) (recur (dec attempts)))))))

(defn- headless-chromium!
  "Start a throwaway headless Chromium showing the synthetic sign-in page."
  []
  (let [profile-dir (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0)))
        browser (.start (ProcessBuilder. ["chromium-browser" "--headless=new" "--no-first-run"
                                          "--remote-debugging-port=0" (str "--user-data-dir=" profile-dir)
                                          sign-in-page]))]
    {:browser browser :endpoint (str "http://127.0.0.1:" (devtools-port! profile-dir))}))

(defflow devtools-types-into-the-focused-field-of-the-chosen-page-flow
  {:init headless-chromium!
   :cleanup (fn [{:keys [browser]}] (.destroyForcibly browser))}
  (flow/flow "text inserted through DevTools lands in the selected field"
             [endpoint (flow/get-state :endpoint)
              typed-value (flow/invoke
                           #(devtools/with-page! endpoint (fn [url] (str/starts-with? url "data:"))
                              (fn [cdp!]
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
   :cleanup (fn [{:keys [browser]}] (.destroyForcibly browser))}
  (flow/flow "no matching tab is a refusal, not a guess"
             [endpoint (flow/get-state :endpoint)
              refusal (flow/invoke #(try (devtools/with-page! endpoint (constantly false) identity)
                                         (catch clojure.lang.ExceptionInfo e (ex-data e))))]
             (match? {:reason :page-not-found} refusal)))
