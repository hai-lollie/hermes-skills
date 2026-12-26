(ns proton-pass.browser-fill-browser-test
  (:require [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.string :as str]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.browser-fill :as browser-fill]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [com.sun.net.httpserver HttpHandler HttpServer HttpsConfigurator HttpsServer]
           [java.lang ProcessBuilder$Redirect ProcessHandle]
           [java.net InetSocketAddress]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.security KeyStore]
           [java.util.concurrent ExecutorService Executors ThreadFactory TimeUnit]
           [javax.net.ssl KeyManagerFactory SSLContext]))

(def ^:private pages
  {"/login" "<!doctype html><form><input id=\"username\"><input id=\"password\" type=\"password\"></form>"
   "/disabled" (str "<!doctype html><form><input id=\"username\" autofocus>"
                    "<input id=\"password\" type=\"password\" disabled></form>")
   "/tampered" (str "<!doctype html><script>Array.prototype.includes = function () { return true; };"
                    "String.prototype.startsWith = function () { return true; };</script>"
                    "<form><input id=\"username\"><input id=\"password\" type=\"password\"></form>")})

(defrecord ItemCredentials [urls on-secret-read]
  pass-cli/Credentials
  (field! [_ {:keys [field]} _reason]
    (on-secret-read)
    (get {"username" "owner@example.test" "password" "synthetic-password"} field))
  (one-time-code! [_ _item _reason] "123456")
  (login-urls! [_ _item _reason] urls)
  (card! [_ _item _reason] nil))

(defn- answer-with-sign-in-pages!
  "Make a server answer each request with the synthetic sign-in page at its path."
  [^HttpServer server]
  (.createContext server "/" (reify HttpHandler
                               (handle [_ exchange]
                                 (let [page (get pages (.getPath (.getRequestURI exchange)) "")
                                       body (.getBytes ^String page "UTF-8")]
                                   (.add (.getResponseHeaders exchange) "Content-Type" "text/html")
                                   (.sendResponseHeaders exchange 200 (alength body))
                                   (with-open [output (.getResponseBody exchange)]
                                     (.write output body)))))))

(defn- form-server!
  "Serve the synthetic sign-in pages on an ephemeral loopback port."
  []
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)]
    (answer-with-sign-in-pages! server)
    (.start server)
    server))

(defn- server-origin
  "Return the loopback origin of a running form server."
  [^HttpServer server]
  (str "http://127.0.0.1:" (.getPort (.getAddress server))))

(defn- devtools-port!
  "Wait for Chromium to publish its DevTools port in the profile directory."
  [profile-dir]
  (let [port-file (io/file profile-dir "DevToolsActivePort")]
    (loop [attempts 100]
      (cond
        (and (.exists port-file) (seq (slurp port-file))) (first (str/split-lines (slurp port-file)))
        (zero? attempts) (throw (ex-info "Chromium did not publish a DevTools port" {}))
        :else (do (Thread/sleep 100) (recur (dec attempts)))))))

(defn- stop-sign-in-browser!
  "Stop the browser with its helpers and the form servers, then delete the temporary profile."
  [{:keys [^Process browser servers profile-dir]}]
  (when browser
    (let [processes (cons (.toHandle browser) (iterator-seq (.iterator (.descendants (.toHandle browser)))))]
      (run! #(.destroyForcibly ^ProcessHandle %) processes)
      (run! #(.get (.onExit ^ProcessHandle %) 5 TimeUnit/SECONDS) processes)))
  (run! #(.stop ^HttpServer % 0) servers)
  (when profile-dir
    (loop [attempts 20]
      (doseq [entry (reverse (file-seq (io/file profile-dir)))]
        (io/delete-file entry true))
      (when (and (.exists (io/file profile-dir)) (pos? attempts))
        (Thread/sleep 100)
        (recur (dec attempts))))))

(defn- sign-in-browser!
  "Start two form servers on different origins and a headless browser, releasing all on failure."
  ([] (sign-in-browser! "chromium-browser" form-server!))
  ([browser-command start-server!]
   (let [acquired (atom {:servers []})]
     (try
       (dotimes [_ 2]
         (swap! acquired update :servers conj (start-server!)))
       (swap! acquired assoc :profile-dir
              (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0))))
       (swap! acquired assoc :browser
              (.start (ProcessBuilder. [browser-command "--headless=new" "--no-first-run" "--disable-breakpad"
                                        "--disable-crash-reporter" "--password-store=basic"
                                        "--remote-debugging-port=0" (str "--user-data-dir=" (:profile-dir @acquired))
                                        "about:blank"])))
       (let [{:keys [servers profile-dir]} @acquired
             endpoint (str "http://127.0.0.1:" (devtools-port! profile-dir))]
         (assoc @acquired
                :item-origin (server-origin (first servers))
                :other-origin (server-origin (second servers))
                :endpoint endpoint
                :with-page! (partial devtools/with-page! endpoint)))
       (catch Exception failure
         (stop-sign-in-browser! @acquired)
         (throw failure))))))

(defn- open-page!
  "Navigate the page to a URL and wait until its form has loaded."
  [cdp! url]
  (cdp! "Page.navigate" {:url url})
  (loop [attempts 100]
    (let [loaded? (get-in (cdp! "Runtime.evaluate"
                                {:expression (str "location.href === " (pr-str url)
                                                  " && document.readyState === 'complete'"
                                                  " && !!document.querySelector('#password')")
                                 :returnByValue true})
                          [:result :value])]
      (cond
        loaded? true
        (zero? attempts) (throw (ex-info "The sign-in page did not load" {:url url}))
        :else (do (Thread/sleep 50) (recur (dec attempts)))))))

(defn- field-values
  "Read the username and password values of the current page."
  [cdp!]
  (get-in (cdp! "Runtime.evaluate"
                {:expression "[document.querySelector('#username').value, document.querySelector('#password').value]"
                 :returnByValue true})
          [:result :value]))

(defn- fill-attempt
  "Open a page, fill the password with credentials for the item URLs, and read the fields back."
  [{:keys [with-page!]} page-url item-urls on-secret-read]
  (with-page! #(not (str/starts-with? % "chrome"))
    (fn [cdp!]
      (open-page! cdp! page-url)
      (let [outcome (try (browser-fill/fill-sign-in! (->ItemCredentials item-urls #(on-secret-read cdp!)) cdp!
                                                     {:item {:vault "Agent Vault" :item "Example Login"}
                                                      :step :password :selector "#password"
                                                      :purpose "Browser suite"})
                         (catch clojure.lang.ExceptionInfo e {:refusal (:reason (ex-data e))}))]
        {:outcome outcome :fields (field-values cdp!)}))))

(defn- no-navigation
  "Leave the page alone while the secret is read."
  [_cdp!])

(defflow real-browser-receives-the-secret-on-the-item-origin-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a page on the item's origin receives the password in its password field"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  [(str (:item-origin fixture) "/login")] no-navigation))]
             (match? {:outcome {:filled :password} :fields ["" "synthetic-password"]} attempt)))

(defflow real-browser-on-another-origin-receives-nothing-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a page whose origin differs from the item's URLs keeps empty fields"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  ["https://account.proton.me/"] no-navigation))]
             (match? {:outcome {:refusal :origin-mismatch} :fields ["" ""]} attempt)))

(defn- sign-in-browser-on-its-own-socket!
  "Start the sign-in browser, reaching its pages over the browser's own DevTools socket."
  []
  (let [{:keys [endpoint] :as fixture} (sign-in-browser!)]
    (assoc fixture :with-page! (fn [page-url-matches? work]
                                 (devtools/with-browser-target! (loopback/browser-socket! endpoint)
                                   (partial devtools/matching-page page-url-matches?)
                                   work)))))

(defflow page-on-the-browsers-own-socket-receives-the-secret-on-the-item-origin-flow
  {:init sign-in-browser-on-its-own-socket! :cleanup stop-sign-in-browser!}
  (flow/flow "over the browser's own socket, a page on the item's origin receives the password"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  [(str (:item-origin fixture) "/login")] no-navigation))]
             (match? {:outcome {:filled :password} :fields ["" "synthetic-password"]} attempt)))

(defflow page-on-the-browsers-own-socket-on-another-origin-receives-nothing-flow
  {:init sign-in-browser-on-its-own-socket! :cleanup stop-sign-in-browser!}
  (flow/flow "over the browser's own socket, a page whose origin differs from the item's URLs keeps empty fields"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  ["https://account.proton.me/"] no-navigation))]
             (match? {:outcome {:refusal :origin-mismatch} :fields ["" ""]} attempt)))

(defflow real-browser-navigating-during-the-secret-read-receives-nothing-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a page that moves to another origin while the secret is read keeps empty fields"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  [(str (:item-origin fixture) "/login")]
                                                  (fn [cdp!]
                                                    (open-page! cdp! (str (:other-origin fixture) "/login")))))]
             (match? {:outcome {:refusal #(contains? #{:origin-mismatch :devtools-error} %)} :fields ["" ""]} attempt)))

(defflow real-browser-tampered-page-cannot-fake-the-origin-check-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a foreign page that overrides built-ins and takes over during the read receives nothing"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/login")
                                                  [(str (:item-origin fixture) "/login")]
                                                  (fn [cdp!]
                                                    (open-page! cdp! (str (:other-origin fixture) "/tampered")))))]
             (match? {:outcome {:refusal #(contains? #{:origin-mismatch :devtools-error} %)} :fields ["" ""]} attempt)))

(defflow real-browser-disabled-field-sends-nothing-elsewhere-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a disabled password field refuses the fill and the focused username stays empty"
             [fixture (flow/get-state identity)
              attempt (flow/invoke #(fill-attempt fixture (str (:item-origin fixture) "/disabled")
                                                  [(str (:item-origin fixture) "/login")] no-navigation))]
             (match? {:outcome {:refusal :focus-failed} :fields ["" ""]} attempt)))

(def ^:private store-passphrase "throwaway")

(defn- end-process!
  "Destroy a process forcibly, wait for it to end and keep the thread's interrupted status."
  [^Process process]
  (.destroyForcibly process)
  (let [interrupted? (atom (Thread/interrupted))]
    (while (= ::interrupted (try (.waitFor process 10 TimeUnit/SECONDS)
                                 (catch InterruptedException _ ::interrupted)))
      (reset! interrupted? true))
    (when @interrupted?
      (.interrupt (Thread/currentThread)))))

(defn- self-signed-store!
  "Create a throwaway key store holding a self-signed certificate, inside a directory."
  [directory]
  (let [store-file (io/file directory "sign-in-site.p12")
        keytool (.start (doto (ProcessBuilder. [(str (io/file (System/getProperty "java.home") "bin" "keytool"))
                                                "-genkeypair" "-alias" "sign-in-site" "-keyalg" "EC"
                                                "-groupname" "secp256r1" "-dname" "CN=shop.example" "-validity" "2"
                                                "-storetype" "PKCS12" "-keystore" (str store-file)
                                                "-storepass" store-passphrase "-keypass" store-passphrase])
                          (.redirectErrorStream true)
                          (.redirectOutput ProcessBuilder$Redirect/DISCARD)))]
    (try
      (when-not (and (.waitFor keytool 60 TimeUnit/SECONDS) (zero? (.exitValue keytool)))
        (throw (ex-info "keytool did not create the throwaway certificate" {})))
      (with-open [stored (io/input-stream store-file)]
        (doto (KeyStore/getInstance "PKCS12")
          (.load stored (.toCharArray ^String store-passphrase))))
      (catch InterruptedException interruption
        (.interrupt (Thread/currentThread))
        (throw interruption))
      (finally
        (end-process! keytool)))))

(defn- stop-bound-server!
  "Stop a bound server, running it first: the JDK frees the port only of a server that ran."
  [^HttpServer server]
  (try (.start server)
       (catch IllegalStateException _already-running nil))
  (.stop server 0))

(defn- connection-threads!
  "Start daemon threads on demand, one for each connection a browser holds open."
  []
  (Executors/newCachedThreadPool
   (reify ThreadFactory
     (newThread [_ task]
       (doto (Thread. ^Runnable task "tls-sign-in-site-connection")
         (.setDaemon true))))))

(defn- end-connection-threads!
  "Shut down the threads a TLS server answers on and wait for them to end."
  [^HttpServer server]
  (when-let [^ExecutorService threads (.getExecutor server)]
    (.shutdownNow threads)
    (.awaitTermination threads 5 TimeUnit/SECONDS)))

(defn- tls-form-server!
  "Serve the synthetic sign-in pages over TLS on a loopback port, on threads of its own."
  ([directory] (tls-form-server! directory answer-with-sign-in-pages!))
  ([directory answer!]
   (let [key-managers (doto (KeyManagerFactory/getInstance (KeyManagerFactory/getDefaultAlgorithm))
                        (.init (self-signed-store! directory) (.toCharArray ^String store-passphrase)))
         tls (doto (SSLContext/getInstance "TLS")
               (.init (.getKeyManagers key-managers) nil nil))
         server (HttpsServer/create (InetSocketAddress. "127.0.0.1" 0) 0)]
     (try
       (.setHttpsConfigurator server (HttpsConfigurator. tls))
       (.setExecutor server (connection-threads!))
       (answer! server)
       (.start server)
       server
       (catch Throwable failure
         (try (stop-bound-server! server)
              (finally (end-connection-threads! server)))
         (throw failure))))))

(defn- stop-tls-sign-in-browser!
  "Stop the TLS fixture's browser and servers, delete its profile and end its threads."
  [{:keys [servers] :as fixture}]
  (try
    (stop-sign-in-browser! fixture)
    (finally
      (run! end-connection-threads! servers))))

(defn- tls-sign-in-browser!
  "Serve the sign-in pages over TLS to a headless browser that maps *.example names to them."
  []
  (let [acquired (atom {:servers []})]
    (try
      (swap! acquired assoc :profile-dir
             (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0))))
      (swap! acquired update :servers conj (tls-form-server! (:profile-dir @acquired)))
      (swap! acquired assoc :browser
             (.start (ProcessBuilder. ["chromium-browser" "--headless=new" "--no-first-run" "--disable-breakpad"
                                       "--disable-crash-reporter" "--password-store=basic"
                                       "--ignore-certificate-errors" "--host-resolver-rules=MAP *.example 127.0.0.1"
                                       "--remote-debugging-port=0" (str "--user-data-dir=" (:profile-dir @acquired))
                                       "about:blank"])))
      (let [{:keys [servers profile-dir]} @acquired]
        (assoc @acquired
               :port (.getPort (.getAddress ^HttpServer (first servers)))
               :with-page! (partial devtools/with-page! (str "http://127.0.0.1:" (devtools-port! profile-dir)))))
      (catch Exception failure
        (stop-tls-sign-in-browser! @acquired)
        (throw failure)))))

(defrecord ReadRecordingCredentials [credentials reads]
  pass-cli/Credentials
  (field! [_ item-field reason]
    (swap! reads conj :field)
    (pass-cli/field! credentials item-field reason))
  (one-time-code! [_ item reason]
    (swap! reads conj :one-time-code)
    (pass-cli/one-time-code! credentials item reason))
  (login-urls! [_ item reason]
    (swap! reads conj :urls)
    (pass-cli/login-urls! credentials item reason))
  (card! [_ item reason]
    (swap! reads conj :card)
    (pass-cli/card! credentials item reason)))

(defn- www-variant-fill-attempt
  "Open the TLS page on one host, fill an item saved for another and report the reads."
  [{:keys [with-page! port]} origin-rules item-host page-host]
  (with-page! #(not (str/starts-with? % "chrome"))
    (fn [cdp!]
      (open-page! cdp! (str "https://" page-host ":" port "/login"))
      (let [reads (atom [])
            item-credentials (->ItemCredentials [(str "https://" item-host ":" port "/")] (constantly nil))
            outcome (try (browser-fill/fill-sign-in! (->ReadRecordingCredentials item-credentials reads) cdp!
                                                     {:item {:vault "Agent Vault" :item "Example Login"}
                                                      :step :password :selector "#password"
                                                      :purpose "Browser suite" :origin-rules origin-rules})
                         (catch clojure.lang.ExceptionInfo e {:refusal (:reason (ex-data e))}))]
        {:outcome outcome :fields (field-values cdp!) :reads @reads}))))

(defflow real-browser-with-the-www-variant-on-receives-the-secret-on-the-items-site-with-or-without-www-flow
  {:init tls-sign-in-browser! :cleanup stop-tls-sign-in-browser!}
  (flow/flow "an https page on the item's host with www. added or removed receives the password"
             [fixture (flow/get-state identity)
              www-added (flow/invoke #(www-variant-fill-attempt fixture {:www-variant true}
                                                                "shop.example" "www.shop.example"))
              www-removed (flow/invoke #(www-variant-fill-attempt fixture {:www-variant true}
                                                                  "www.shop.example" "shop.example"))
              :let [filled {:outcome {:filled :password} :fields ["" "synthetic-password"] :reads [:urls :field]}]]
             (match? {:www-added filled :www-removed filled}
                     {:www-added www-added :www-removed www-removed})))

(defflow real-browser-www-page-or-other-subdomain-receives-nothing-unless-the-variant-allows-it-flow
  {:init tls-sign-in-browser! :cleanup stop-tls-sign-in-browser!}
  (flow/flow (str "the www host with the rule off, and another subdomain with the rule on, keep empty fields:"
                  " only the item's URL list is read, no secret field or code")
             [fixture (flow/get-state identity)
              variant-off (flow/invoke #(www-variant-fill-attempt fixture {:www-variant false}
                                                                  "shop.example" "www.shop.example"))
              other-subdomain (flow/invoke #(www-variant-fill-attempt fixture {:www-variant true}
                                                                      "shop.example" "login.shop.example"))
              :let [refused {:outcome {:refusal :origin-mismatch} :fields ["" ""] :reads [:urls]}]]
             (match? {:variant-off refused :other-subdomain refused}
                     {:variant-off variant-off :other-subdomain other-subdomain})))

(defn- fill-outcome-on-host
  "Fill an item saved for shop.example on one host and name what was filled or why not."
  [fixture page-host]
  (try (let [{:keys [outcome]} (www-variant-fill-attempt fixture {:www-variant true} "shop.example" page-host)]
         (or (:filled outcome) (:refusal outcome)))
       (catch clojure.lang.ExceptionInfo failure
         (select-keys (ex-data failure) [:reason :method]))))

(defflow one-tls-fixture-serves-four-host-names-in-a-row-flow
  {:init tls-sign-in-browser! :cleanup stop-tls-sign-in-browser!}
  (flow/flow "one fixture answers a navigation to each of four host names and then to the first again"
             [fixture (flow/get-state identity)
              outcomes (flow/invoke #(mapv (partial fill-outcome-on-host fixture)
                                           ["shop.example" "www.shop.example" "login.shop.example"
                                            "m.shop.example" "shop.example"]))]
             (match? [:password :password :origin-mismatch :origin-mismatch :password] outcomes)))

(defflow stopping-the-tls-fixture-ends-its-connection-threads-flow
  {:init tls-sign-in-browser! :cleanup stop-tls-sign-in-browser!}
  (flow/flow "after pages kept connections open, stopping the fixture leaves none of its threads running"
             [fixture (flow/get-state identity)
              outcomes (flow/invoke #(mapv (partial fill-outcome-on-host fixture)
                                           ["shop.example" "www.shop.example"]))
              :let [^ExecutorService threads (.getExecutor ^HttpServer (first (:servers fixture)))]
              running-before-the-stop? (flow/invoke #(not (.isTerminated threads)))
              _ (flow/invoke #(stop-tls-sign-in-browser! fixture))]
             (match? {:outcomes [:password :password] :running-before-the-stop? true :ended-by-the-stop? true}
                     {:outcomes outcomes
                      :running-before-the-stop? running-before-the-stop?
                      :ended-by-the-stop? (.isTerminated threads)})))

(defflow failed-browser-start-releases-servers-and-profile-flow
  (flow/flow "a browser that cannot start leaves no profile on disk"
             [profiles (flow/return #(set (filter (fn [entry] (str/starts-with? entry "proton-pass-chromium"))
                                                  (.list (io/file (System/getProperty "java.io.tmpdir"))))))
              before (flow/invoke profiles)
              refusal (flow/invoke #(try (sign-in-browser! "/nonexistent/chromium-browser" form-server!)
                                         (catch java.io.IOException e (class e))))
              after (flow/invoke profiles)]
             (match? {:refusal java.io.IOException :leftovers #{}}
                     {:refusal refusal :leftovers (set/difference after before)})))

(defn- port-open?
  "Tell whether something still accepts connections on a loopback port."
  [port]
  (try (with-open [_ (java.net.Socket. "127.0.0.1" (int port))] true)
       (catch java.io.IOException _ false)))

(defflow failed-second-server-stops-the-first-flow
  (flow/flow "a server that cannot start releases the server created before it"
             [started (flow/invoke #(atom []))
              refusal (flow/invoke #(try (sign-in-browser! "chromium-browser"
                                                           (fn []
                                                             (if (seq @started)
                                                               (throw (java.net.BindException. "Address in use"))
                                                               (let [server (form-server!)]
                                                                 (swap! started conj server)
                                                                 server))))
                                         (catch java.net.BindException e (class e))))]
             (match? {:refusal java.net.BindException :first-port-open? false}
                     {:refusal refusal
                      :first-port-open? (port-open? (.getPort (.getAddress ^HttpServer (first @started))))})))

(defn- throwaway-directory!
  "Create a private directory for one flow, in the shape stop-sign-in-browser! releases."
  []
  {:profile-dir (str (Files/createTempDirectory "proton-pass-keystore" (make-array FileAttribute 0)))})

(defn- live-children
  "List the live child processes of this JVM."
  []
  (set (filter #(.isAlive ^ProcessHandle %) (iterator-seq (.iterator (.children (ProcessHandle/current)))))))

(defn- interrupted-store-creation!
  "Create the key store on an already interrupted thread and report how things were left."
  [directory]
  (let [children-before (live-children)
        report (promise)
        worker (Thread. (fn []
                          (.interrupt (Thread/currentThread))
                          (let [failure (try (self-signed-store! directory)
                                             nil
                                             (catch Throwable thrown (class thrown)))]
                            (deliver report
                                     {:failure failure
                                      :thread-still-interrupted? (.isInterrupted (Thread/currentThread))
                                      :keytool-children-left-alive
                                      (count (set/difference (live-children) children-before))}))))]
    (.start worker)
    (deref report 30000 :no-report)))

(defflow interrupted-certificate-creation-leaves-no-keytool-running-flow
  {:init throwaway-directory! :cleanup stop-sign-in-browser!}
  (flow/flow "an interrupted key store creation ends keytool, waits for it and keeps the thread interrupted"
             [directory (flow/get-state :profile-dir)
              report (flow/invoke #(interrupted-store-creation! directory))]
             (match? {:failure InterruptedException :thread-still-interrupted? true :keytool-children-left-alive 0}
                     report)))

(defflow tls-server-that-fails-after-binding-its-port-is-stopped-flow
  {:init throwaway-directory! :cleanup stop-sign-in-browser!}
  (flow/flow "a failure while the bound TLS server is being set up leaves no listening port or thread pool behind"
             [directory (flow/get-state :profile-dir)
              half-built (flow/invoke #(atom nil))
              refusal (flow/invoke
                       #(try (tls-form-server! directory
                                               (fn [^HttpServer server]
                                                 (reset! half-built {:port (.getPort (.getAddress server))
                                                                     :threads (.getExecutor server)})
                                                 (throw (IllegalStateException. "The pages could not be registered"))))
                             (catch IllegalStateException e (class e))))
              :let [{:keys [port ^ExecutorService threads]} @half-built]]
             (match? {:refusal IllegalStateException :port-was-bound? true :port-still-open? false
                      :connection-threads-ended? true}
                     {:refusal refusal
                      :port-was-bound? (pos-int? port)
                      :port-still-open? (port-open? port)
                      :connection-threads-ended? (.isTerminated threads)})))
