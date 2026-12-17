(ns email-reader.plugin.staged
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [email-reader.logic.payload :as payload]
            [email-reader.plugin.provider :as provider])
  (:import [java.nio.file Files LinkOption]
           [java.nio.file.attribute PosixFilePermission]))

(def ^:private shared-permissions
  #{PosixFilePermission/GROUP_READ PosixFilePermission/GROUP_WRITE PosixFilePermission/GROUP_EXECUTE
    PosixFilePermission/OTHERS_READ PosixFilePermission/OTHERS_WRITE PosixFilePermission/OTHERS_EXECUTE})

(defn- staged-mail!
  "The agent's staged MCP output, refused unless only its owner can read it."
  [staged-file]
  (let [path (.toPath (io/file staged-file))
        permissions (set (Files/getPosixFilePermissions path (make-array LinkOption 0)))]
    (when (some shared-permissions permissions)
      (throw (ex-info "Staged mail file must be private" {})))
    (json/read-str (slurp staged-file) :key-fn keyword)))

(defn- page-for-token
  "The staged page a token names: the first page for nil, else the page after the one pointing to it."
  [pages page-token]
  (if (nil? page-token)
    (first pages)
    (some (fn [[earlier later]] (when (= page-token (str (:nextPage earlier))) later))
          (partition 2 1 pages))))

(defrecord StagedProvider [staged-file]
  provider/MailProvider
  (envelope-page [_ _ page-token]
    (let [page (page-for-token (:pages (staged-mail! staged-file)) page-token)]
      (when-not page
        (throw (ex-info "Staged page missing" {:page-token page-token})))
      (payload/listing page)))
  (read-message [_ envelope]
    (let [message (some #(when (= (str (:id %)) (str (:id envelope))) %)
                        (:reads (staged-mail! staged-file)))]
      (when-not message
        (throw (ex-info "Staged message missing" {:envelope-id (:id envelope)})))
      (payload/message-for-envelope message envelope)))
  (attachment-bytes [_ _ _]
    (throw (ex-info "Mail provider cannot read attachments" {:provider-type :mcp})))
  (page-support? [_] true))

(defn staged-provider
  "A provider reading the search pages and message reads the agent staged from MCP tools."
  [{:keys [staged-file]} _settings]
  (->StagedProvider staged-file))
