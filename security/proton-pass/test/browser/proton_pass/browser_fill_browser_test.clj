(ns proton-pass.browser-fill-browser-test
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.plugin.browser-fill :as browser-fill]
            [proton-pass.plugin.devtools :as devtools]
            [proton-pass.plugin.pass-cli :as pass-cli]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [com.sun.net.httpserver HttpHandler HttpServer]
           [java.lang ProcessHandle]
           [java.net InetSocketAddress]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(def ^:private sign-in-form
  "<!doctype html><form><input id=\"username\"><input id=\"password\" type=\"password\"></form>")

(defrecord ItemCredentials [urls]
  pass-cli/Credentials
  (field! [_ {:keys [field]} _reason] (get {"username" "owner@example.test" "password" "synthetic-password"} field))
  (one-time-code! [_ _item _reason] "123456")
  (login-urls! [_ _item _reason] urls))

(defn- sign-in-server!
  "Serve the synthetic sign-in form on an ephemeral loopback port."
  []
  (let [server (HttpServer/create (InetSocketAddress. "127.0.0.1" 0) 0)
        body (.getBytes ^String sign-in-form "UTF-8")]
    (.createContext server "/" (reify HttpHandler
                                 (handle [_ exchange]
                                   (.add (.getResponseHeaders exchange) "Content-Type" "text/html")
                                   (.sendResponseHeaders exchange 200 (alength body))
                                   (with-open [output (.getResponseBody exchange)]
                                     (.write output body)))))
    (.start server)
    server))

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
  "Stop the browser with its helpers, the form server, and delete the temporary profile."
  [{:keys [^Process browser ^HttpServer server profile-dir]}]
  (when browser
    (let [processes (cons (.toHandle browser) (iterator-seq (.iterator (.descendants (.toHandle browser)))))]
      (run! #(.destroyForcibly ^ProcessHandle %) processes)
      (run! #(.get (.onExit ^ProcessHandle %) 5 TimeUnit/SECONDS) processes)))
  (when server (.stop server 0))
  (loop [attempts 20]
    (doseq [entry (reverse (file-seq (io/file profile-dir)))]
      (io/delete-file entry true))
    (when (and (.exists (io/file profile-dir)) (pos? attempts))
      (Thread/sleep 100)
      (recur (dec attempts)))))

(defn- sign-in-browser!
  "Start a form server and a headless Chromium showing it."
  []
  (let [server (sign-in-server!)
        page-url (str "http://127.0.0.1:" (.getPort (.getAddress server)) "/login")
        profile-dir (str (Files/createTempDirectory "proton-pass-chromium" (make-array FileAttribute 0)))
        browser (.start (ProcessBuilder. ["chromium-browser" "--headless=new" "--no-first-run" "--disable-breakpad"
                                          "--disable-crash-reporter" "--password-store=basic" "--remote-debugging-port=0"
                                          (str "--user-data-dir=" profile-dir) page-url]))
        fixture {:server server :browser browser :profile-dir profile-dir :page-url page-url}]
    (try
      (assoc fixture :endpoint (str "http://127.0.0.1:" (devtools-port! profile-dir)))
      (catch Exception failure
        (stop-sign-in-browser! fixture)
        (throw failure)))))

(defn- await-form!
  "Wait until the sign-in form has loaded in the page."
  [cdp!]
  (loop [attempts 100]
    (let [loaded? (get-in (cdp! "Runtime.evaluate"
                                {:expression "document.readyState === 'complete' && !!document.querySelector('#password')"
                                 :returnByValue true})
                          [:result :value])]
      (cond
        loaded? true
        (zero? attempts) (throw (ex-info "The sign-in form did not load" {}))
        :else (do (Thread/sleep 50) (recur (dec attempts)))))))

(defn- fill-and-read
  "Fill the password with credentials for the given item URLs and read the field back."
  [endpoint page-url item-urls]
  (devtools/with-page! endpoint #(str/starts-with? % page-url)
    (fn [cdp!]
      (await-form! cdp!)
      (let [outcome (try (browser-fill/fill-sign-in! (->ItemCredentials item-urls) cdp!
                                                     {:item {:vault "Agent Vault" :item "Example Login"}
                                                      :step :password :selector "#password"
                                                      :purpose "Browser suite"})
                         (catch clojure.lang.ExceptionInfo e {:refusal (:reason (ex-data e))}))]
        {:outcome outcome
         :field (get-in (cdp! "Runtime.evaluate" {:expression "document.querySelector('#password').value"
                                                  :returnByValue true})
                        [:result :value])}))))

(defflow real-browser-receives-the-secret-on-the-item-origin-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a page on the item's origin receives the password in its password field"
             [endpoint (flow/get-state :endpoint)
              page-url (flow/get-state :page-url)
              attempt (flow/invoke #(fill-and-read endpoint page-url [page-url]))]
             (match? {:outcome {:filled :password} :field "synthetic-password"} attempt)))

(defflow real-browser-on-another-origin-receives-nothing-flow
  {:init sign-in-browser! :cleanup stop-sign-in-browser!}
  (flow/flow "a page whose origin differs from the item's URLs keeps an empty field"
             [endpoint (flow/get-state :endpoint)
              page-url (flow/get-state :page-url)
              attempt (flow/invoke #(fill-and-read endpoint page-url ["https://account.proton.me/"]))]
             (match? {:outcome {:refusal :origin-mismatch} :field ""} attempt)))
