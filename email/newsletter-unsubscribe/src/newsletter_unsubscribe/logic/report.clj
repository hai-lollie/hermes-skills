(ns newsletter-unsubscribe.logic.report
  (:require [clojure.string :as str]
            [newsletter-unsubscribe.logic.newsletter :as newsletter])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]))

(def ^:private message-fields
  [:message-id :sent-at :subject :provider :mailbox :envelope-id :unsubscribe])

(defn- single-line
  "Replace control and formatting characters with one safe space."
  [value]
  (-> (str (or value ""))
      (str/replace #"[\p{Cc}\p{Cf}]" " ")
      (str/replace #"\s+" " ")
      str/trim))

(defn- sender-key
  "Return the canonical dictionary key for a campaign sender."
  [campaign]
  (str/lower-case (single-line (get-in campaign [:sender :email]))))

(defn- campaign-id
  "Derive a stable opaque campaign identity from the sender address."
  [campaign]
  (let [digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes (sender-key campaign) StandardCharsets/UTF_8))]
    (str "campaign-" (apply str (map #(format "%02x" %) digest)))))

(defn- snapshot
  "Keep only sanitized campaign fields required for reports and actions."
  [campaign]
  {:campaign-id (campaign-id campaign)
   :sender (let [sender (select-keys (:sender campaign) [:name :email])]
             (-> sender
                 (update :name single-line)
                 (update :email single-line)))
   :messages (mapv (fn [message]
                     (-> (select-keys message message-fields)
                         (update :sent-at single-line)
                         (update :subject single-line)))
                   (:messages campaign))})

(defn- message-line
  "Format one email's date, subject and unsubscribe evidence."
  [{:keys [sent-at subject unsubscribe]}]
  (str "  - " (single-line sent-at) " | " (single-line subject) " | "
       (single-line (or (:url unsubscribe) "No verified HTTPS unsubscribe link"))))

(defn- campaign-block
  "Format one numbered sender, opaque identity and every matched email."
  [index {:keys [sender messages campaign-id]}]
  (str (inc index) ". " (single-line (:name sender)) " <" (single-line (:email sender)) "> ("
       (count messages) " emails) [" campaign-id "]\n"
       (str/join "\n" (map message-line messages))))

(defn- weekly-text
  "Build the complete approval prompt for the regular scheduler chat."
  [report-id campaigns]
  (str "Weekly newsletter candidates\nReport ID: " report-id "\n\n"
       (str/join "\n\n" (map-indexed campaign-block campaigns))
       "\n\nFor each number, choose `a` to unsubscribe or `b` to move all matched emails to Trash. "
       "Examples: `1a`, `1b`, or `1a 2b`. No action happens without your explicit reply."))

(defn delivery-text
  "The pending report's text, noting how many senders wait for the next one, or nil."
  [{:keys [pending waiting]}]
  (when-let [text (get-in pending [:weekly :text])]
    (let [senders (count waiting)]
      (cond-> text
        (pos? senders) (str "\n\nFound since this report: newsletters from " senders
                            (if (= 1 senders) " sender. They wait" " senders. They wait") " for the next report.")))))

(defn- without-messages-of
  "Campaigns by ID without any message the other campaigns list, whoever its sender is."
  [campaigns-by-id others-by-id]
  (let [other-messages (mapcat :messages (vals others-by-id))
        identity-of (newsletter/message-identities (concat other-messages (mapcat :messages (vals campaigns-by-id))))
        listed (into #{} (map identity-of) other-messages)]
    (into {}
          (keep (fn [[id campaign]]
                  (when-let [messages (seq (remove (comp listed identity-of) (:messages campaign)))]
                    [id (assoc campaign :messages (vec messages))])))
          campaigns-by-id)))

(defn record-campaigns
  "Record a new report; while one is unacknowledged, keep it and let new campaigns wait."
  [state campaigns scanned-at]
  (let [found (->> campaigns
                   (map snapshot)
                   (remove #(= :unsubscribe (get-in state [:resolutions (:campaign-id %) :action])))
                   (into {} (map (juxt :campaign-id identity))))
        pending? (some? (get-in state [:pending :weekly]))
        fresh (if pending? (without-messages-of found (:campaigns state)) found)
        campaign-map (merge-with (fn [waited newer]
                                   (update newer :messages #(vec (sort-by newsletter/sent-at (concat (:messages waited) %)))))
                                 (without-messages-of (:waiting state) fresh)
                                 fresh)
        snapshots (vec (sort-by sender-key (vals campaign-map)))]
    (if pending?
      (cond-> state
        (seq campaign-map) (assoc :waiting campaign-map))
      (cond-> (assoc (dissoc state :waiting) :version 1 :campaigns campaign-map)
        (seq snapshots) (assoc-in [:pending :weekly]
                                  {:report-id scanned-at
                                   :text (weekly-text scanned-at snapshots)
                                   :campaigns snapshots
                                   :created-at scanned-at})
        (empty? snapshots) (assoc :pending {})))))

(defn acknowledge-report
  "Clear only the currently pending report with the same opaque report ID."
  [state report-id delivered-at]
  (let [current-report-id (get-in state [:pending :weekly :report-id])]
    (when (or (nil? current-report-id) (not= report-id current-report-id))
      (throw (ex-info "Report acknowledgement does not match the pending report"
                      {:expected-report-id current-report-id :report-id report-id})))
    (assoc state :pending {} :last-report-at delivered-at)))

(defn resolve-campaign
  "Record one externally verified unsubscribe or Trash resolution."
  ([state campaign-id action resolved-at]
   (resolve-campaign state campaign-id action resolved-at {}))
  ([state campaign-id action resolved-at {:keys [verification-method]}]
   (let [campaign (get-in state [:campaigns campaign-id])
         verified-reply? (= :verified-reply verification-method)]
     (when-not campaign
       (throw (ex-info "Unknown newsletter campaign" {:campaign-id campaign-id})))
     (when-not (#{:unsubscribe :trash} action)
       (throw (ex-info "Unsupported campaign action" {:action action})))
     (when (and (= :unsubscribe action) (not-any? :unsubscribe (:messages campaign))
                (not verified-reply?))
       (throw (ex-info "Campaign has no verified HTTPS unsubscribe link"
                       {:campaign-id campaign-id})))
     (if (= :unsubscribe (get-in state [:resolutions campaign-id :action]))
       state
       (let [waiting (cond-> (:waiting state)
                       (= :unsubscribe action) (dissoc campaign-id))]
         (cond-> (-> (dissoc state :waiting)
                     (assoc-in [:resolutions campaign-id]
                               (cond-> {:action action :resolved-at resolved-at}
                                 (and (= :unsubscribe action) verified-reply?)
                                 (assoc :verification-method :verified-reply))))
           (seq waiting) (assoc :waiting waiting)))))))
