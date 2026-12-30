(ns firecrawl-web.fake-provider
  (:require [clojure.data.json :as json]
            [clojure.string :as str])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.net InetAddress InetSocketAddress]
           [java.util.concurrent Executors]))

(def balance-path "/v2/team/credit-usage")
(def queue-path "/v2/team/queue-status")

(defn balance-answer
  "What the provider answers when asked for the credits that remain."
  [credits]
  {:status 200 :body {:success true
                      :data {:remainingCredits credits :planCredits 1000
                             :billingPeriodStart "2026-02-20T00:00:00.000Z"
                             :billingPeriodEnd "2026-03-20T00:00:00.000Z"}}})

(defn queue-answer
  "What the provider answers about the jobs an account may run at once."
  [most]
  {:status 200 :body {:success true :jobsInQueue 1 :activeJobsInQueue 1 :waitingJobsInQueue 0 :maxConcurrency most}})

(defn- note-pages!
  "Count the pages being read at this moment, and the most there ever were."
  [busy path change]
  (when (= "/v2/scrape" path)
    (swap! busy (fn [{:keys [now peak]}]
                  (let [now (+ now change)]
                    {:now now :peak (max now peak)})))))

(defn- next-answer!
  "The answer scripted for a path; of several, each is given once and the last one stays."
  [answers path]
  (let [scripted (get @answers path {:status 404 :body {:success false :error "Not found"}})]
    (if (vector? scripted)
      (do (when (next scripted)
            (swap! answers update path subvec 1))
          (first scripted))
      scripted)))

(defn- answer!
  "Note one API request and send the answer scripted for its path."
  [{:keys [answers requests busy]} ^HttpExchange exchange]
  (let [path (str (.getRequestURI exchange))
        body (slurp (.getRequestBody exchange))
        {:keys [status body headers delay-ms]} (do (when (str/starts-with? path "/v2/")
                                    (swap! requests conj {:path path
                                                          :method (.getRequestMethod exchange)
                                                          :key (.getFirst (.getRequestHeaders exchange) "Authorization")
                                                          :body
                                                          (when (seq body) (json/read-str body :key-fn keyword))}))
                                  (next-answer! answers path))
        sent (.getBytes (if (string? body) body (json/write-str body)) "UTF-8")]
    (note-pages! busy path 1)
    (Thread/sleep (long (or delay-ms 0)))
    (note-pages! busy path -1)
    (doseq [[header value] headers]
      (.set (.getResponseHeaders exchange) header value))
    (.sendResponseHeaders exchange status (count sent))
    (with-open [out (.getResponseBody exchange)]
      (.write out sent))))

(defn start!
  "Serve scripted answers on a free loopback port; :answers, :requests and :busy are atoms."
  []
  (let [server (HttpServer/create (InetSocketAddress. (InetAddress/getLoopbackAddress) 0) 0)
        answers (atom {balance-path (balance-answer 3000) queue-path (queue-answer 4)})
        requests (atom [])
        provider {:answers answers :requests requests :busy (atom {:now 0 :peak 0})}]
    (.createContext server "/" (reify HttpHandler (handle [_ exchange] (answer! provider exchange))))
    (.setExecutor server (Executors/newCachedThreadPool))
    (.start server)
    (assoc provider
           :api-url (str "http://127.0.0.1:" (.getPort (.getAddress server)) "/v2")
           :stop! #(.stop server 0))))
