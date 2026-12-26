(ns proton-pass.managed-browser-flow-test
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.managed-browser :as managed-browser]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private browser-path "/devtools/browser/synthetic")

(defn- port-file!
  "Write the port file a running Chromium leaves in its profile directory."
  [workspace profile port-file-text modified-at]
  (let [port-file (io/file workspace profile "DevToolsActivePort")]
    (io/make-parents port-file)
    (spit port-file port-file-text)
    (.setLastModified port-file modified-at)))

(defn- version-answer
  "Build a browser's own answer to every path, naming the given browser path."
  [path]
  (fn [port _] (json/write-str {:Browser "Chrome/0" :webSocketDebuggerUrl (str "ws://127.0.0.1:" port path)})))

(defn- serving!
  "Keep a server for the flow's cleanup and return its port."
  [servers server]
  (swap! servers conj server)
  (:port server))

(defn- live-browser!
  "Run a fake managed browser with its port file in a profile and return its endpoint."
  [{:keys [workspace servers]} profile modified-at]
  (let [port (serving! servers (loopback/answering-server! (version-answer browser-path)))]
    (port-file! workspace profile (str port "\n" browser-path) modified-at)
    (str "http://127.0.0.1:" port)))

(defn- managed-browsers
  "Give a flow a Hermes home and a place to keep the servers it starts."
  []
  {:workspace (workspace/workspace!) :servers (atom [])})

(defn- stop-managed-browsers!
  "Stop every server the flow started, then delete its Hermes home."
  [{:keys [servers] :as state}]
  (run! #((:stop! %)) @servers)
  (workspace/delete-workspace! state))

(defn- discovery!
  "Discover the endpoint, or return the refusal; :stuck when it does not finish."
  ([workspace] (discovery! workspace (managed-browser/current-user-id!)))
  ([workspace user-id]
   (let [discovered (future (try
                              (:endpoint (managed-browser/running-browser! workspace user-id))
                              (catch clojure.lang.ExceptionInfo refusal (ex-data refusal))))
         outcome (deref discovered 10000 :stuck)]
     (future-cancel discovered)
     outcome)))

(defflow newest-running-managed-browser-is-chosen-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "discovery follows the newest port file across throwaway, persistent and copied profiles"
             [{:keys [workspace] :as state} (flow/get-state identity)
              browsers (flow/invoke
                        #(mapv (fn [[profile modified-at]]
                                 {:started (live-browser! state profile modified-at) :chosen (discovery! workspace)})
                               [["cache/browser/chromium/ephemeral" 2000000]
                                ["browser-data/older" 1000000]
                                ["browser-data/shared" 3000000]
                                ["browser-data" 4000000]
                                ["browser-profile/chromium" 5000000]]))
              :let [[throwaway _ shared root copied] (map :started browsers)]]
             (match? [throwaway throwaway shared root copied] (map :chosen browsers))))

(defflow port-files-without-their-browser-are-skipped-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "a newer port file never wins unless the browser that wrote it answers on its port"
             [{:keys [workspace servers] :as state} (flow/get-state identity)
              live (flow/invoke #(live-browser! state "cache/browser/chromium/ephemeral" 2000000))
              chosen (flow/invoke
                      #(update-vals {:crashed-browser (str (loopback/unused-port!) "\n" browser-path)
                                     :port-taken-by-another-browser
                                     (str (serving! servers (loopback/answering-server!
                                                             (version-answer "/devtools/browser/another")))
                                          "\n" browser-path)
                                     :port-taken-by-a-web-page
                                     (str (serving! servers (loopback/answering-server! (constantly "<html></html>")))
                                          "\n" browser-path)
                                     :impossible-port (str "99999\n" browser-path)
                                     :empty-file ""}
                                    (fn [port-file-text]
                                      (port-file! workspace "browser-data/shared" port-file-text 3000000)
                                      (discovery! workspace))))]
             (match? {:crashed-browser live
                      :port-taken-by-another-browser live
                      :port-taken-by-a-web-page live
                      :impossible-port live
                      :empty-file live}
                     chosen)))

(defflow a-stalled-answer-is-skipped-and-released-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "a program that never finishes answering is skipped and its connection is closed"
             [{:keys [workspace servers] :as state} (flow/get-state identity)
              live (flow/invoke #(live-browser! state "cache/browser/chromium/ephemeral" 2000000))
              outcome (flow/invoke
                       #(let [stalled (loopback/stalled-server!)]
                          (port-file! workspace "browser-data/shared"
                                      (str (serving! servers stalled) "\n" browser-path) 3000000)
                          {:chosen (discovery! workspace) :released (deref (:released stalled) 8000 :still-open)}))]
             (match? {:chosen live :released true} outcome)))

(defflow a-browser-of-another-user-is-refused-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "the right browser ID is not enough when another user's program listens on the port"
             [{:keys [workspace] :as state} (flow/get-state identity)
              outcome (flow/invoke
                       #(let [endpoint (live-browser! state "browser-data/shared" 3000000)
                              own-id (managed-browser/current-user-id!)]
                          {:own? (= endpoint (discovery! workspace own-id))
                           :someone-elses (discovery! workspace (inc own-id))}))]
             (match? {:own? true :someone-elses {:reason :browser-not-found}} outcome)))

(defflow no-running-managed-browser-is-a-refusal-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "without a running browser discovery refuses instead of guessing an endpoint"
             [workspace (flow/get-state :workspace)
              refusals (flow/invoke
                        #(let [no-profile (discovery! workspace)]
                           (port-file! workspace "browser-data/shared"
                                       (str (loopback/unused-port!) "\n" browser-path) 3000000)
                           {:no-profile no-profile :crashed-browser (discovery! workspace)}))]
             (match? {:no-profile {:reason :browser-not-found}
                      :crashed-browser {:reason :browser-not-found}}
                     refusals)))

(defn- page-refusal!
  "Ask for a page of a browser whose ID and page list are as given once it was chosen."
  [{:keys [workspace servers]} id-once-chosen page-list]
  (let [current-path (atom browser-path)
        server (loopback/answering-server!
                (fn [port path]
                  (if (= "/json/list" path)
                    (do (reset! current-path id-once-chosen) page-list)
                    ((version-answer @current-path) port path))))]
    (port-file! workspace "browser-data/shared" (str (serving! servers server) "\n" browser-path) 3000000)
    (try
      (managed-browser/with-page! workspace (constantly true) (constantly :worked))
      (catch clojure.lang.ExceptionInfo refusal (:reason (ex-data refusal)))
      (catch Exception _ :other-failure))))

(defflow a-failed-page-search-says-whether-the-browser-is-gone-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "a failure before the page opens is :browser-not-found only when the browser was replaced"
             [state (flow/get-state identity)
              refusals (flow/invoke
                        #(let [another-path "/devtools/browser/another"]
                           {:replaced-without-pages (page-refusal! state another-path "[]")
                            :replaced-by-a-web-page (page-refusal! state another-path "<html></html>")
                            :running-without-pages (page-refusal! state browser-path "[]")
                            :running-with-a-broken-list (page-refusal! state browser-path "<html></html>")}))]
             (match? {:replaced-without-pages :browser-not-found
                      :replaced-by-a-web-page :browser-not-found
                      :running-without-pages :page-not-found
                      :running-with-a-broken-list :other-failure}
                     refusals)))

(defn- target-offer!
  "Ask for a target of a browser listing own and foreign targets; report what the chooser saw."
  [{:keys [workspace servers]} id-once-chosen]
  (let [current-path (atom browser-path)
        offered (atom :never-asked)
        server (loopback/answering-server!
                (fn [port path]
                  (if (= "/json/list" path)
                    (do (reset! current-path id-once-chosen)
                        (json/write-str
                         [{:id "PAGE-1" :type "page" :url "https://shop.example/"
                           :webSocketDebuggerUrl (str "ws://127.0.0.1:" port "/devtools/page/PAGE-1")}
                          {:id "FRAME-1" :type "iframe" :url "https://fields.example/" :parentId "PAGE-1"
                           :webSocketDebuggerUrl (str "ws://127.0.0.1:" port "/devtools/page/FRAME-1")}
                          {:id "FRAME-2" :type "iframe" :url "https://fields.example/" :parentId "PAGE-1"
                           :webSocketDebuggerUrl (str "ws://127.0.0.1:" (inc port) "/devtools/page/FRAME-2")}]))
                    ((version-answer @current-path) port path))))]
    (port-file! workspace "browser-data/shared" (str (serving! servers server) "\n" browser-path) 3000000)
    {:refusal (try
                (managed-browser/with-target! workspace
                  (fn [targets] (reset! offered (mapv :id targets)) nil)
                  (constantly :worked))
                (catch clojure.lang.ExceptionInfo refusal (:reason (ex-data refusal))))
     :offered @offered}))

(defflow the-chooser-sees-only-the-browsers-own-targets-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "pages and frames on the browser's own port are offered, and a replaced browser is gone"
             [state (flow/get-state identity)
              outcomes (flow/invoke #(hash-map :running (target-offer! state browser-path)
                                               :replaced (target-offer! state "/devtools/browser/another")))]
             (match? {:running {:offered ["PAGE-1" "FRAME-1"] :refusal :page-not-found}
                      :replaced {:offered ["PAGE-1" "FRAME-1"] :refusal :browser-not-found}}
                     outcomes)))

(defflow a-recheck-that-cannot-finish-keeps-the-original-failure-flow
  {:init managed-browsers :cleanup stop-managed-browsers!}
  (flow/flow "when the kernel's socket tables become unreadable, the first failure is still the one reported"
             [{:keys [workspace servers]} (flow/get-state identity)
              outcome (flow/invoke
                       #(let [readable? (atom true)
                              socket-tables! @#'managed-browser/socket-tables!
                              server (loopback/answering-server!
                                      (fn [port path]
                                        (if (= "/json/list" path)
                                          (do (reset! readable? false) "[]")
                                          ((version-answer browser-path) port path))))]
                          (port-file! workspace "browser-data/shared"
                                      (str (serving! servers server) "\n" browser-path) 3000000)
                          (with-redefs-fn {#'managed-browser/socket-tables!
                                           (fn []
                                             (if @readable?
                                               (socket-tables!)
                                               (throw (java.io.IOException. "Too many open files"))))}
                            (fn []
                              (try
                                (managed-browser/with-page! workspace (constantly true) (constantly :worked))
                                (catch Exception failure
                                  {:reason (:reason (ex-data failure))
                                   :noted (mapv ex-message (.getSuppressed failure))}))))))]
             (match? {:reason :page-not-found :noted ["Too many open files"]} outcome)))
