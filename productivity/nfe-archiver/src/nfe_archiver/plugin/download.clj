(ns nfe-archiver.plugin.download
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [nfe-archiver.logic.download :as document])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Redirect HttpRequest HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.nio.file CopyOption Files StandardCopyOption]
           [java.nio.file.attribute FileAttribute]
           [java.time Duration]))

(defn- fetch-response!
  "Fetch one bounded response without executing page scripts."
  [url {:keys [allow-http? max-bytes] :or {max-bytes 20971520}}]
  (let [uri (URI. url)]
    (when-not (or (= "https" (.getScheme uri)) (and allow-http? (= "http" (.getScheme uri))))
      (throw (ex-info "Fiscal downloads require HTTPS" {:reason :invalid-download-url})))
    (let [client (-> (HttpClient/newBuilder)
                     (.connectTimeout (Duration/ofSeconds 15))
                     (.followRedirects HttpClient$Redirect/ALWAYS)
                     .build)
          request (-> (HttpRequest/newBuilder uri)
                      (.timeout (Duration/ofSeconds 30))
                      (.header "User-Agent" "NFeArchiver/1.0")
                      .GET
                      .build)
          response (.send client request (HttpResponse$BodyHandlers/ofInputStream))]
      (when-not (= 200 (.statusCode response))
        (throw (ex-info "Fiscal download failed" {:reason :download-failed :status (.statusCode response)})))
      (with-open [input (.body response)]
        (let [bytes (.readNBytes input (int (inc max-bytes)))
              content-type (-> response .headers (.firstValue "content-type") (.orElse ""))]
          (when (> (count bytes) max-bytes)
            (throw (ex-info "Fiscal download exceeds the byte limit" {:reason :download-too-large})))
          {:url (str (.uri response))
           :content-type content-type
           :body (if (str/includes? content-type "text/")
                   (String. bytes StandardCharsets/UTF_8)
                   bytes)})))))

(defn- save-pdf!
  "Write PDF bytes beside their destination and atomically publish them."
  [destination bytes]
  (let [target (.getAbsoluteFile (io/file destination))
        parent (.toPath (.getParentFile target))]
    (Files/createDirectories parent (make-array FileAttribute 0))
    (let [temporary (Files/createTempFile parent ".nfe-download" ".pdf" (make-array FileAttribute 0))]
      (try
        (Files/write temporary bytes (make-array java.nio.file.OpenOption 0))
        (Files/move temporary (.toPath target)
                    (into-array CopyOption [StandardCopyOption/REPLACE_EXISTING
                                            StandardCopyOption/ATOMIC_MOVE]))
        (finally (Files/deleteIfExists temporary))))
    {:kind :pdf :path (.getPath target)}))

(defn download-pdf!
  "Download a direct or iframe-linked fiscal PDF to a fixed destination."
  ([url destination] (download-pdf! url destination {}))
  ([url destination options]
   (loop [current-url url redirects 0]
     (let [{:keys [kind] :as outcome} (document/document-response
                                       (fetch-response! current-url options))]
       (case kind
         :pdf (save-pdf! destination (:bytes outcome))
         :pdf-link (if (< redirects 2)
                     (recur (:url outcome) (inc redirects))
                     (throw (ex-info "Too many fiscal PDF redirects" {:reason :too-many-redirects})))
         (throw (ex-info "Fiscal page has no direct PDF download" {:reason :unsupported-download})))))))
