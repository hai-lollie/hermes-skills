(ns proton-pass.devtools-flow-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [proton-pass.plugin.devtools :as devtools]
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
  "Start a throwaway headless browser showing the synthetic sign-in page."
  ([] (headless-chromium! "chromium-browser" 100))
  ([browser-command port-attempts]
   (let [profile-dir (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0)))
         browser (volatile! nil)]
     (try
       (vreset! browser (.start (ProcessBuilder. [browser-command "--headless=new" "--no-first-run" "--disable-breakpad"
                                                  "--disable-crash-reporter" "--password-store=basic"
                                                  "--remote-debugging-port=0" (str "--user-data-dir=" profile-dir)
                                                  sign-in-page])))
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
