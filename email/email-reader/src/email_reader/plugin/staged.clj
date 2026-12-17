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

(defn- staged-snapshot!
  "The staged search pages and the message reads indexed by envelope ID, first read first."
  [staged-file]
  (let [{:keys [pages reads]} (staged-mail! staged-file)]
    {:pages pages
     :reads (reduce (fn [indexed message]
                      (update indexed (str (:id message)) #(or % message)))
                    {}
                    reads)}))

(defn- page-for-token
  "The staged page a token names; nil names the first page."
  [pages page-token]
  (if (nil? page-token)
    (first pages)
    (some (fn [[earlier later]] (when (= page-token (str (:nextPage earlier))) later))
          (partition 2 1 pages))))

(defrecord StagedProvider [staged-file snapshot]
  provider/MailProvider
  (envelope-page [_ _ page-token _]
    (let [page (page-for-token (:pages @snapshot) page-token)]
      (when-not page
        (throw (ex-info "Staged page missing" {:page-token page-token})))
      (payload/listing page)))
  (read-message [_ envelope]
    (let [message (get (:reads @snapshot) (str (:id envelope)))]
      (when-not message
        (throw (ex-info "Staged message missing" {:envelope-id (:id envelope)})))
      (payload/message-for-envelope message envelope)))
  (attachment-bytes [_ _ _]
    (throw (ex-info "Mail provider cannot read attachments" {:provider-type :mcp})))
  (page-support? [_] true))

(defn staged-provider
  "A provider reading, once, the search pages and message reads staged from MCP tools."
  [{:keys [staged-file]} _settings]
  (->StagedProvider staged-file (delay (staged-snapshot! staged-file))))
