(ns package-tracker.logic.delivery-schedule
  (:require [package-tracker.logic.page :as page]
            [tick.core :as t])
  (:import [java.time ZoneId]))

(defn- local-time
  "Validate a strict HH:mm value and return its tick time."
  [fixed-time]
  (when-not (and (string? fixed-time) (re-matches #"(?:[01]\d|2[0-3]):[0-5]\d" fixed-time))
    (throw (ex-info "Invalid delivery time" {:fixed-time fixed-time})))
  (t/time fixed-time))

(defn- cron-schedule
  "Convert one validated fixed time into a cron schedule map."
  [fixed-time timezone]
  (let [local-time (local-time fixed-time)]
    {:time fixed-time
     :schedule (format "%d %d * * *" (t/minute local-time) (t/hour local-time))
     :timezone timezone}))

(defn usable-timezone
  "The configured timezone, refused unless it is a known zone name."
  [timezone]
  (when-not (and (string? timezone) (contains? (ZoneId/getAvailableZoneIds) timezone))
    (throw (page/refusal :invalid-timezone
                         [[[:schedule :timezone]
                           "must be your zone's name, such as Europe/Lisbon, in config.local.edn"]])))
  timezone)

(defn cron-schedules
  "Map unique fixed delivery times to independent cron schedules."
  [delivery-schedule]
  (let [fixed-times (:times delivery-schedule)
        timezone (usable-timezone (:timezone delivery-schedule))]
    (when-not (apply distinct? fixed-times)
      (throw (ex-info "Duplicate delivery time" {:times fixed-times})))
    (mapv #(cron-schedule % timezone) fixed-times)))
