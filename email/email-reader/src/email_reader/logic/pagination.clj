(ns email-reader.logic.pagination
  (:require [clojure.string :as str]
            [email-reader.logic.message :as message]))

(defn- envelope-identity
  "The identity a resume anchor uses: the provider id, else the RFC Message-ID."
  [envelope]
  (message/first-present (:id envelope) (:messageId envelope) (:message-id envelope)))

(defn- rfc-identity
  "The RFC Message-ID of an envelope, never its provider id."
  [envelope]
  (message/first-present (:messageId envelope) (:message-id envelope)))

(def ^:private token-rejection
  "Command output wording that names a refused page token, as opposed to an outage."
  #"(?i)\b(?:(?:bad|invalid|expired|rejected)\s+page\s+token|page\s+token\s+(?:(?:was|is|has\s+been)\s+)?(?:rejected|expired|invalid))\b")

(defn page-token-rejected?
  "True when a failed command's stderr or stdout says it refused the page token."
  [output]
  (boolean (and (string? output) (re-find token-rejection output))))

(defn- page-stop
  "The gap that ends the walk after this page, or nil when the next page should be read."
  [{:keys [max-pages page-support?]} {:keys [pages seen-tokens]} next-page capped? page-fit?]
  (cond
    (and capped? (not page-fit?)) :envelope-cap-reached
    (nil? next-page) nil
    (not page-support?) :pagination-unsupported
    (contains? seen-tokens next-page) :page-token-repeated
    capped? :envelope-cap-reached
    (>= pages max-pages) :page-cap-reached))

(defn- same-id?
  "True for two IDs with the same trimmed text, as a consumer may have stored one."
  [left right]
  (= (str/trim (str left)) (str/trim (str right))))

(defn- anchor-for
  "The resume anchor naming the last kept envelope, or the gap explaining why none can."
  [kept-envelopes listed-envelopes]
  (let [anchor (envelope-identity (peek kept-envelopes))]
    (cond
      (nil? anchor) {:gap :resume-anchor-unavailable}
      (< 1 (count (filter #(same-id? anchor (envelope-identity %)) listed-envelopes)))
      {:gap :resume-anchor-ambiguous}
      :else {:anchor {:after-envelope-id anchor :after-message-id (rfc-identity (peek kept-envelopes))}})))

(defn- resume-point
  "Where a later walk continues after a cap, by the last envelope kept when it has an ID."
  [stop page-token next-page page-fit? kept-page listed-envelopes]
  (when (#{:envelope-cap-reached :page-cap-reached} stop)
    (let [{:keys [anchor gap]} (anchor-for kept-page listed-envelopes)]
      (cond
        anchor {:resume (assoc anchor :page-token page-token :page-complete? false)}
        page-fit? {:resume {:page-token next-page :page-complete? true :after-envelope-id nil :after-message-id nil}}
        :else {:gap gap}))))

(defn- after-anchor
  "The envelopes after the anchor, or all of them with a gap when the anchor is gone."
  [page-envelopes anchor? anchor-key anchor-id]
  (let [from-anchor (drop-while (complement anchor?) page-envelopes)]
    (if (seq from-anchor)
      {:envelopes (vec (rest from-anchor)) :gaps []}
      {:envelopes page-envelopes :gaps [{:gap :resume-anchor-missing anchor-key anchor-id}]})))

(defn- last-read?
  "True for the envelope with the resume ID, unless it lists another Message-ID."
  [{:keys [after-envelope-id after-message-id]} envelope]
  (let [listed-id (rfc-identity envelope)]
    (and (same-id? after-envelope-id (envelope-identity envelope))
         (or (nil? after-message-id)
             (nil? listed-id)
             (same-id? after-message-id listed-id)))))

(defn- first-page-envelopes
  "The first page's envelopes after whichever resume anchor the walk was given."
  [listed {:keys [after-envelope-id after-message-id] :as limits}]
  (cond
    after-envelope-id (after-anchor listed #(last-read? limits %) :envelope-id after-envelope-id)
    after-message-id (after-anchor listed #(= after-message-id (rfc-identity %)) :message-id after-message-id)
    :else {:envelopes listed :gaps []}))

(defn- before-stop
  "The resumed envelopes before the stop anchor, and whether the listed page held it."
  [listed-envelopes resumed-envelopes until-message-id]
  (let [stop? #(= until-message-id (rfc-identity %))
        first-stop (when until-message-id (first (keep-indexed #(when (stop? %2) %1) listed-envelopes)))
        resume-boundary (- (count listed-envelopes) (count resumed-envelopes))]
    (cond
      (nil? first-stop) {:envelopes resumed-envelopes :reached? false}
      (< first-stop resume-boundary) {:envelopes [] :reached? true}
      :else {:envelopes (subvec (vec listed-envelopes) resume-boundary first-stop) :reached? true})))

(defn- coverage
  "The walk's final account: envelopes read, visible gaps, and how to resume."
  [{:keys [envelopes gaps envelope-pages page-order]} resume history-exhausted?]
  {:envelopes envelopes
   :gaps gaps
   :resume resume
   :anchor-reached? false
   :history-exhausted? history-exhausted?
   :envelope-pages (vec envelope-pages)
   :page-order (vec page-order)})

(defn- exhausted
  "The account of a walk that read all history, noting a stop anchor it never met."
  [kept until-message-id]
  (coverage (cond-> kept
              until-message-id (update :gaps conj {:gap :stop-anchor-missing :message-id until-message-id}))
            nil
            true))

(defn- start-point
  "The resume point a walk was given, as a walk with no progress would report it."
  [{:keys [page-token after-envelope-id after-message-id]}]
  (cond-> {:page-token page-token :page-complete? (and (nil? after-envelope-id) (nil? after-message-id))}
    after-envelope-id (assoc :after-envelope-id after-envelope-id)
    after-message-id (assoc :after-message-id after-message-id)))

(defn- without-budget
  "A walk allowed nothing: no lookup, the budget's gap, and the resume point it was given."
  [gap limits]
  (coverage {:envelopes [] :gaps [{:gap gap}]} (start-point limits) false))

(defn- stopped
  "The account of a walk stopped by a gap, noting when a capped page cannot be resumed."
  [kept stop current-token next-page page-fit? kept-page listed-envelopes]
  (let [{:keys [resume gap]} (resume-point stop current-token next-page page-fit? kept-page listed-envelopes)]
    (coverage (update kept :gaps into (cond-> [{:gap stop}] gap (conj {:gap gap})))
              resume
              false)))

(defn walk
  "Read pages from page-at within the limits, reporting every coverage gap."
  [{:keys [max-envelopes max-pages page-token until-message-id] :as limits} page-at]
  (cond
    (< max-pages 1) (without-budget :page-cap-reached limits)
    (< max-envelopes 1) (without-budget :envelope-cap-reached limits)
    :else
    (loop [progress {:page-token page-token :pages 0 :seen-tokens #{page-token} :envelopes [] :gaps []
                     :envelope-pages [] :page-order []}]
      (let [{:keys [envelopes pages] current-token :page-token} progress
            {listed :envelopes listed-next :next-page error :error page-gaps :gaps
             rejected? :page-token-rejected?} (page-at current-token)
            listed-progress (-> progress
                                (update :pages inc)
                                (update :page-order conj current-token)
                                (update :gaps into (map #(assoc % :page-token current-token)) page-gaps))]
        (if error
          (coverage (update listed-progress :gaps conj (cond-> {:gap :search-failed :error error}
                                                         rejected? (assoc :page-token-rejected? true)))
                    nil
                    false)
          (let [{resumed-envelopes :envelopes anchor-gaps :gaps} (if (zero? pages)
                                                                   (first-page-envelopes listed limits)
                                                                   {:envelopes listed :gaps []})
                {page-envelopes :envelopes reached? :reached?} (before-stop listed resumed-envelopes until-message-id)
                next-page (when-not reached? listed-next)
                read-progress (update listed-progress :gaps into anchor-gaps)
                remaining (- max-envelopes (count envelopes))
                page-fit? (<= (count page-envelopes) remaining)
                capped? (or (not page-fit?) (and (some? next-page) (= (count page-envelopes) remaining)))
                kept-page (vec (take remaining page-envelopes))
                kept (-> read-progress
                         (update :envelopes into kept-page)
                         (update :envelope-pages into (repeat (count kept-page) current-token)))
                read-before? (and (seq listed) (empty? resumed-envelopes))
                stop (page-stop (cond-> limits read-before? (update :max-pages max 2))
                                read-progress next-page capped? page-fit?)]
            (cond
              stop (stopped kept stop current-token next-page page-fit? kept-page listed)
              reached? (assoc (coverage kept nil false) :anchor-reached? true)
              (nil? next-page) (exhausted kept until-message-id)
              :else (recur (-> kept
                               (assoc :page-token next-page)
                               (update :seen-tokens conj next-page))))))))))

(def ^:private moot-after-stop
  "Walk gaps about the walk's end that a read stopped before that end no longer reaches."
  #{:envelope-cap-reached :page-cap-reached :resume-anchor-unavailable :resume-anchor-ambiguous})

(defn- listed-gap?
  "True for a walk gap that still holds once reading stops on the given listed pages."
  [listed-pages {:keys [gap page-token]}]
  (if (= :envelope-unreadable gap)
    (contains? listed-pages page-token)
    (not (contains? moot-after-stop gap))))

(defn stop-before-unreadable
  "Cut a walk before its read at index failed: the envelopes kept and where to resume."
  [{:keys [envelopes gaps envelope-pages page-order]} limits failed]
  (let [failed-page (nth envelope-pages failed)
        listed-pages (set (take (inc (.indexOf ^java.util.List page-order failed-page)) page-order))
        read (subvec envelopes 0 failed)
        read-on-page (into [] (keep-indexed #(when (= failed-page (nth envelope-pages %1)) %2)) read)
        anchor (:anchor (anchor-for read-on-page read-on-page))
        [kept resume] (cond
                        (zero? failed) [[] (start-point limits)]
                        (empty? read-on-page) [read {:page-token failed-page :page-complete? true
                                                     :after-envelope-id nil :after-message-id nil}]
                        anchor [read (assoc anchor :page-token failed-page :page-complete? false)]
                        :else [[] (start-point limits)])]
    {:envelopes kept
     :gaps (filterv #(listed-gap? listed-pages %) gaps)
     :resume resume
     :anchor-reached? false
     :history-exhausted? false}))
