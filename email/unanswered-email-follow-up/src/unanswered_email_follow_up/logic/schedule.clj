(ns unanswered-email-follow-up.logic.schedule
  (:require [tick.core :as t])
  (:import [java.time ZoneId]))

(def ^:private weekday-numbers
  {:monday 1 :tuesday 2 :wednesday 3 :thursday 4 :friday 5 :saturday 6 :sunday 7})

(defn- local-time
  "Validate a strict HH:mm value and return its tick time."
  [fixed-time]
  (when-not (and (string? fixed-time) (re-matches #"(?:[01]\d|2[0-3]):[0-5]\d" fixed-time))
    (throw (ex-info "Invalid delivery time" {:fixed-time fixed-time})))
  (t/time fixed-time))

(defn- cron-schedule
  "Convert one weekday and fixed time into a cron schedule map."
  [weekday fixed-time timezone]
  (let [parsed-time (local-time fixed-time)
        weekday-number (or (weekday-numbers weekday)
                           (throw (ex-info "Invalid delivery weekday" {:weekday weekday})))]
    {:weekday weekday
     :time fixed-time
     :schedule (format "%d %d * * %d" (t/minute parsed-time) (t/hour parsed-time) weekday-number)
     :timezone timezone}))

(defn- usable-timezone
  "The configured timezone, refused unless it is a known zone name."
  [timezone]
  (when-not (and (string? timezone) (contains? (ZoneId/getAvailableZoneIds) timezone))
    (throw (ex-info "Set :schedule :timezone to your zone's name, such as Europe/Lisbon, in config.local.edn"
                    {:reason :invalid-timezone :setting [:schedule :timezone]})))
  timezone)

(defn cron-schedules
  "Map unique weekday and fixed-time pairs to independent cron schedules."
  [{:keys [weekdays times timezone]}]
  (let [pairs (for [weekday weekdays fixed-time times] [weekday fixed-time])]
    (when (and (seq pairs) (not (apply distinct? pairs)))
      (throw (ex-info "Duplicate delivery schedule" {:weekdays weekdays :times times})))
    (mapv (fn [[weekday fixed-time]] (cron-schedule weekday fixed-time (usable-timezone timezone))) pairs)))
