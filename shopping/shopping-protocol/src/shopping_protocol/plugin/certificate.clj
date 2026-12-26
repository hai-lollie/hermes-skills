(ns shopping-protocol.plugin.certificate
  (:require [clojure.string :as str])
  (:import [java.net ConnectException InetSocketAddress Socket SocketTimeoutException UnknownHostException]
           [java.security.cert CertificateExpiredException CertificateNotYetValidException X509Certificate]
           [java.time Duration Instant]
           [javax.net.ssl SNIHostName SSLContext SSLSocket]))

(def ^:private default-timeout-ms 10000)

(defn- causes
  "An exception followed by every cause below it."
  [error]
  (take-while some? (iterate #(.getCause ^Throwable %) error)))

(defn- failure-reason
  "Name why the TLS connection failed from the exception chain."
  [error]
  (let [chain (causes error)
        messages (str/join " " (keep #(.getMessage ^Throwable %) chain))]
    (cond
      (some #(instance? CertificateExpiredException %) chain) :expired
      (some #(instance? CertificateNotYetValidException %) chain) :not-yet-valid
      (some #(instance? UnknownHostException %) chain) :unreachable
      (some #(instance? ConnectException %) chain) :unreachable
      (some #(instance? SocketTimeoutException %) chain) :unreachable
      (re-find #"(?i)no subject alternative|no name matching|subject alternative names" messages) :hostname-mismatch
      (re-find #"(?i)PKIX|unable to find valid certification path|certificate_unknown" messages) :untrusted
      :else :handshake-failed)))

(defn- verified-socket!
  "Open a TLS socket that verifies the certificate chain and the host name."
  [^SSLContext context host port timeout-ms]
  (let [plain (doto (Socket.) (.connect (InetSocketAddress. ^String host (int port)) (int timeout-ms)))
        socket ^SSLSocket (.createSocket (.getSocketFactory context) plain ^String host (int port) true)
        parameters (doto (.getSSLParameters socket)
                     (.setEndpointIdentificationAlgorithm "HTTPS"))]
    (when-not (re-matches #"[\d.:]+" host)
      (.setServerNames parameters [(SNIHostName. ^String host)]))
    (.setSSLParameters socket parameters)
    (.setSoTimeout socket (int timeout-ms))
    socket))

(defn certificate-check!
  "Connect over TLS and report whether the site's certificate is valid for its host."
  [{:keys [host port ssl-context timeout-ms]}]
  (try
    (with-open [socket ^SSLSocket (verified-socket! (or ssl-context (SSLContext/getDefault)) host (or port 443)
                                                    (or timeout-ms default-timeout-ms))]
      (.startHandshake socket)
      (let [leaf ^X509Certificate (doto ^X509Certificate (first (.getPeerCertificates (.getSession socket)))
                                    (.checkValidity))
            expires (.toInstant (.getNotAfter leaf))]
        {:certificate :valid
         :host host
         :issuer (str (.getIssuerX500Principal leaf))
         :expires (str expires)
         :days-left (.toDays (Duration/between (Instant/now) expires))}))
    (catch Exception error
      {:certificate (failure-reason error) :host host})))
