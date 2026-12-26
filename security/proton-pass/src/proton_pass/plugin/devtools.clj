(ns proton-pass.plugin.devtools
  (:require [clojure.data.json :as json]
            [proton-pass.logic.remote-browser :as remote-browser])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpResponse$BodyHandlers WebSocket WebSocket$Listener]
           [java.time Duration]
           [java.util.concurrent CompletableFuture TimeUnit]))

(def ^:private command-timeout-ms 10000)

(def ^:private version-timeout-ms 2000)

(defn browser-version!
  "Read what the program at a DevTools endpoint says it is; nil without a timely answer."
  [endpoint]
  (let [request (.build (HttpRequest/newBuilder (URI. (str endpoint "/json/version"))))
        answer (.sendAsync (HttpClient/newHttpClient) request (HttpResponse$BodyHandlers/ofString))]
    (try
      (json/read-str (.body (.get answer version-timeout-ms TimeUnit/MILLISECONDS)) :key-fn keyword)
      (catch Exception _ nil)
      (finally
        (.cancel answer true)))))

(defn- listed-targets!
  "List every target a DevTools endpoint exposes: pages, frames, workers and others."
  [client endpoint]
  (let [request (.build (.timeout (HttpRequest/newBuilder (URI. (str endpoint "/json/list")))
                                  (Duration/ofSeconds 5)))
        body (.body (.send client request (HttpResponse$BodyHandlers/ofString)))]
    (json/read-str body :key-fn keyword)))

(defn- reply-listener!
  "Build a WebSocket listener that delivers each complete reply to its pending promise."
  [pending]
  (let [buffer (StringBuilder.)]
    (reify WebSocket$Listener
      (onText [_ socket text last?]
        (.append buffer text)
        (when last?
          (let [reply (json/read-str (str buffer) :key-fn keyword)]
            (.setLength buffer 0)
            (when-let [waiting (some->> (:id reply) (get @pending))]
              (deliver waiting reply))))
        (.request socket 1)
        nil))))

(defn- failure-in-the-browsers-words
  "Describe a failed command with the message of a browser on this machine."
  [method error]
  {:reason :devtools-error :method method :message (:message error)})

(defn- command-sender!
  "Build a DevTools command function over one open socket, for a session when named."
  [^WebSocket socket pending describe-failure]
  (let [next-id (atom 0)]
    (fn [session-id method params]
      (let [id (swap! next-id inc)
            reply (promise)
            command (cond-> {:id id :method method :params params}
                      session-id (assoc :sessionId session-id))]
        (swap! pending assoc id reply)
        (.join (.sendText socket (json/write-str command) true))
        (let [answer (deref reply command-timeout-ms ::timed-out)]
          (swap! pending dissoc id)
          (cond
            (= ::timed-out answer) (throw (ex-info "DevTools command timed out"
                                                   {:reason :devtools-timeout :method method}))
            (:error answer) (throw (ex-info "DevTools command failed" (describe-failure method (:error answer))))
            :else (:result answer)))))))

(defn with-target!
  "Pass work the commands of the trusted listed target that choose-target picks."
  [endpoint trusted-target? choose-target work]
  (let [client (HttpClient/newHttpClient)
        target (choose-target (filter trusted-target? (listed-targets! client endpoint)))]
    (when-not target
      (throw (ex-info "No browser page matches" {:reason :page-not-found})))
    (let [pending (atom {})
          socket (.get (.buildAsync (.newWebSocketBuilder client)
                                    (URI. (:webSocketDebuggerUrl target))
                                    (reply-listener! pending))
                       5 TimeUnit/SECONDS)]
      (try
        (work (partial (command-sender! socket pending failure-in-the-browsers-words) nil))
        (finally
          (.abort socket))))))

(defn matching-page
  "Choose the first listed page whose URL matches."
  [page-url-matches? targets]
  (first (filter #(and (= "page" (:type %)) (page-url-matches? (:url %))) targets)))

(defn with-page!
  "Open the first trusted page whose URL matches and pass its command function to work."
  ([endpoint page-url-matches? work]
   (with-page! endpoint (constantly true) page-url-matches? work))
  ([endpoint trusted-page? page-url-matches? work]
   (with-target! endpoint trusted-page? (partial matching-page page-url-matches?) work)))

(defn- unreachable
  "The refusal for a socket that cannot be opened: it names the failure, never the address."
  [^Exception failure]
  (ex-info "The browser's DevTools socket could not be opened"
           {:reason :browser-unreachable
            :failure (.getName (class (or (.getCause failure) failure)))}))

(defn release-opening!
  "Cancel a socket that is still opening, and abort one that opened in the meantime."
  [^CompletableFuture opening]
  (when-not (.cancel opening true)
    (when-let [^WebSocket opened (try (.getNow opening nil) (catch Exception _ nil))]
      (.abort opened))))

(defn- browser-socket!
  "Open a browser's own DevTools socket, letting go of an attempt that fails."
  [socket-address pending]
  (let [opening (try
                  (.buildAsync (.newWebSocketBuilder (HttpClient/newHttpClient))
                               (URI. socket-address)
                               (reply-listener! pending))
                  (catch Exception failure
                    (throw (unreachable failure))))]
    (try
      (.get opening 5 TimeUnit/SECONDS)
      (catch Exception failure
        (release-opening! opening)
        (throw (unreachable failure))))))

(defn with-browser-target!
  "Pass work the commands of the target choose-target picks on a browser's own socket."
  [socket-address choose-target work]
  (let [pending (atom {})
        socket (browser-socket! socket-address pending)]
    (try
      (let [command! (command-sender! socket pending remote-browser/command-failure)
            target (choose-target (remote-browser/listed-targets (command! nil "Target.getTargets" {})))]
        (when-not target
          (throw (ex-info "No browser page matches" {:reason :page-not-found})))
        (work (partial command! (remote-browser/attached-session
                                 (command! nil "Target.attachToTarget" {:targetId (:id target) :flatten true})))))
      (finally
        (.abort socket)))))
