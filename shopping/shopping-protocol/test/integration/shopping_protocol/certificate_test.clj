(ns shopping-protocol.certificate-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is use-fixtures]]
            [matcher-combinators.test :refer [match?]]
            [shopping-protocol.plugin.certificate :as certificate])
  (:import [com.sun.net.httpserver HttpsConfigurator HttpsServer]
           [java.net InetAddress InetSocketAddress ServerSocket Socket SocketTimeoutException]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.security KeyStore]
           [javax.net.ssl KeyManagerFactory SSLContext SSLSocket TrustManagerFactory]))

(def ^:private store-password "test-only-password")

(def ^:dynamic *workspace* nil)

(defn- delete-tree!
  "Delete a directory and everything below it."
  [root]
  (doseq [file (reverse (file-seq (io/file root)))]
    (io/delete-file file true)))

(use-fixtures :each
  (fn [test]
    (let [root (str (Files/createTempDirectory "shopping-protocol-certificate" (make-array FileAttribute 0)))]
      (try
        (binding [*workspace* root] (test))
        (finally (delete-tree! root))))))

(defn- host-key-store!
  "Generate a self-signed certificate for one DNS name with keytool and load it."
  [host file-name validity-args]
  (let [path (str *workspace* "/" file-name)
        command (concat ["keytool" "-genkeypair" "-alias" "site" "-keyalg" "RSA" "-keysize" "2048"
                         "-dname" (str "CN=" host) "-ext" (str "SAN=dns:" host) "-storetype" "PKCS12"
                         "-keystore" path "-storepass" store-password "-keypass" store-password]
                        (or (seq validity-args) ["-validity" "3"]))
        process (.start (.redirectErrorStream (ProcessBuilder. ^java.util.List (vec command)) true))]
    (slurp (.getInputStream process))
    (assert (zero? (.waitFor process)) "keytool failed")
    (doto (KeyStore/getInstance "PKCS12")
      (.load (io/input-stream path) (.toCharArray store-password)))))

(defn- key-store!
  "Generate a self-signed certificate for localhost with keytool and load it."
  [file-name & validity-args]
  (host-key-store! "localhost" file-name validity-args))

(defn- server-context
  "An SSL context that serves the store's certificate."
  [store]
  (let [keys (doto (KeyManagerFactory/getInstance (KeyManagerFactory/getDefaultAlgorithm))
               (.init store (.toCharArray store-password)))]
    (doto (SSLContext/getInstance "TLS") (.init (.getKeyManagers keys) nil nil))))

(defn- trusting-context
  "A client SSL context that trusts only the store's certificate."
  [store]
  (let [trust (doto (TrustManagerFactory/getInstance (TrustManagerFactory/getDefaultAlgorithm)) (.init store))]
    (doto (SSLContext/getInstance "TLS") (.init nil (.getTrustManagers trust) nil))))

(defn- with-https-server!
  "Serve HTTPS on a free loopback port with the store's certificate while work runs."
  [store work]
  (let [server (HttpsServer/create (InetSocketAddress. "127.0.0.1" 0) 0)]
    (.setHttpsConfigurator server (HttpsConfigurator. (server-context store)))
    (.start server)
    (try (work (.getPort (.getAddress server)))
         (finally (.stop server 0)))))

(defn- keytool!
  "Run keytool with these arguments; fail the test when it fails."
  [& args]
  (let [process (.start (.redirectErrorStream (ProcessBuilder. ^java.util.List (vec (cons "keytool" args))) true))]
    (slurp (.getInputStream process))
    (assert (zero? (.waitFor process)) (str "keytool failed: " (first args)))))

(defn- load-store
  "Load a PKCS12 store from the workspace, closing the file afterwards."
  [file-name]
  (with-open [in (io/input-stream (str *workspace* "/" file-name))]
    (doto (KeyStore/getInstance "PKCS12")
      (.load in (.toCharArray store-password)))))

(defn- authority-signed-stores!
  "A server store for localhost signed by a test authority with the given dates, and a store trusting it."
  [& validity-args]
  (let [file #(str *workspace* "/" %)
        store ["-storetype" "PKCS12" "-storepass" store-password]]
    (apply keytool! "-genkeypair" "-alias" "authority" "-keyalg" "RSA" "-dname" "CN=Test Authority"
           "-ext" "bc:c" "-keystore" (file "authority.p12") "-validity" "3" store)
    (apply keytool! "-exportcert" "-rfc" "-alias" "authority" "-keystore" (file "authority.p12")
           "-file" (file "authority.pem") store)
    (apply keytool! "-genkeypair" "-alias" "site" "-keyalg" "RSA" "-dname" "CN=localhost"
           "-keystore" (file "site.p12") store)
    (apply keytool! "-certreq" "-alias" "site" "-keystore" (file "site.p12") "-file" (file "site.csr") store)
    (apply keytool! (concat ["-gencert" "-rfc" "-alias" "authority" "-keystore" (file "authority.p12")
                             "-infile" (file "site.csr") "-outfile" (file "site.pem") "-ext" "SAN=dns:localhost"]
                            validity-args store))
    (apply keytool! "-importcert" "-noprompt" "-alias" "authority" "-keystore" (file "site.p12")
           "-file" (file "authority.pem") store)
    (apply keytool! "-importcert" "-alias" "site" "-keystore" (file "site.p12") "-file" (file "site.pem") store)
    (apply keytool! "-importcert" "-noprompt" "-alias" "authority" "-keystore" (file "trust.p12")
           "-file" (file "authority.pem") store)
    {:server (load-store "site.p12") :trust (load-store "trust.p12")}))

(defn- connection-closed-after-handshake!
  "Run work against a one-handshake TLS server: its outcome and whether the client hung up."
  [store work]
  (with-open [listener (ServerSocket. 0 1 (InetAddress/getLoopbackAddress))]
    (let [hung-up (future
                    (with-open [^Socket connection (.accept listener)]
                      (.setSoTimeout connection 5000)
                      (let [tls (doto ^SSLSocket (.createSocket (.getSocketFactory (server-context store))
                                                                connection nil false)
                                  (.setUseClientMode false)
                                  (.startHandshake))]
                        (.read (.getInputStream tls))
                        (.setSoTimeout connection 2000)
                        (try (= -1 (.read (.getInputStream connection)))
                             (catch SocketTimeoutException _ false)))))
          outcome (work (.getLocalPort listener))]
      {:outcome outcome :hung-up? (deref hung-up 10000 :no-answer)})))

(defn- closed-port!
  "A loopback port with nothing listening."
  []
  (with-open [socket (ServerSocket. 0)] (.getLocalPort socket)))

(deftest a-trusted-certificate-for-the-host-is-valid
  (let [store (key-store! "valid.p12")]
    (with-https-server! store
      (fn [port]
        (is (match? {:certificate :valid :host "localhost" :days-left #(<= 1 % 3)}
                    (certificate/certificate-check! {:host "localhost" :port port
                                                     :ssl-context (trusting-context store)})))))))

(deftest the-check-closes-its-connection-to-the-site
  (let [store (key-store! "closing.p12")
        check #(certificate/certificate-check! {:host "localhost" :port % :ssl-context (trusting-context store)})]
    (is (match? {:outcome {:certificate :valid} :hung-up? true}
                (connection-closed-after-handshake! store check)))))

(deftest a-certificate-nobody-vouches-for-is-untrusted
  (let [store (key-store! "untrusted.p12")]
    (with-https-server! store
      (fn [port]
        (is (match? {:certificate :untrusted}
                    (certificate/certificate-check! {:host "localhost" :port port})))))))

(deftest a-certificate-for-another-host-is-a-mismatch
  (let [store (key-store! "mismatch.p12")]
    (with-https-server! store
      (fn [port]
        (is (match? {:certificate :hostname-mismatch}
                    (certificate/certificate-check! {:host "127.0.0.1" :port port
                                                     :ssl-context (trusting-context store)})))))))

(deftest a-trusted-certificate-for-another-name-is-a-mismatch
  (let [store (host-key-store! "other.example" "other-name.p12" nil)]
    (with-https-server! store
      (fn [port]
        (is (match? {:certificate :hostname-mismatch}
                    (certificate/certificate-check! {:host "localhost" :port port
                                                     :ssl-context (trusting-context store)})))))))

(deftest an-expired-certificate-is-refused
  (let [store (key-store! "expired.p12" "-startdate" "-10d" "-validity" "2")]
    (with-https-server! store
      (fn [port]
        (is (match? {:certificate :expired}
                    (certificate/certificate-check! {:host "localhost" :port port
                                                     :ssl-context (trusting-context store)})))))))

(deftest an-expired-certificate-from-a-trusted-authority-is-expired
  (let [{:keys [server trust]} (authority-signed-stores! "-startdate" "-10d" "-validity" "2")]
    (with-https-server! server
      (fn [port]
        (is (match? {:certificate :expired}
                    (certificate/certificate-check! {:host "localhost" :port port
                                                     :ssl-context (trusting-context trust)})))))))

(deftest a-certificate-whose-validity-has-not-started-is-refused
  (let [{:keys [server trust]} (authority-signed-stores! "-startdate" "+10d" "-validity" "2")]
    (with-https-server! server
      (fn [port]
        (is (match? {:certificate :not-yet-valid}
                    (certificate/certificate-check! {:host "localhost" :port port
                                                     :ssl-context (trusting-context trust)})))))))

(deftest a-site-that-does-not-answer-is-unreachable
  (is (match? {:certificate :unreachable}
              (certificate/certificate-check! {:host "localhost" :port (closed-port!) :timeout-ms 2000}))))
