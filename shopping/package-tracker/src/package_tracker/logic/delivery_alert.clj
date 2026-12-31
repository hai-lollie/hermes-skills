(ns package-tracker.logic.delivery-alert
  (:require [tick.core :as t]))

(defn- quiet?
  "Whether a local time falls inside quiet hours, which may cross midnight."
  [local-time {:keys [from to]}]
  (let [starts (t/time from)
        ends (t/time to)
        started? (t/>= local-time starts)
        unfinished? (t/< local-time ends)]
    (if (t/< starts ends)
      (and started? unfinished?)
      (or started? unfinished?))))

(defn quiet-now?
  "Whether a moment falls inside the user's quiet hours, if any are set."
  [{:keys [timezone quiet-hours]} now]
  (boolean (and quiet-hours (quiet? (t/time (t/in (t/instant now) timezone)) quiet-hours))))

(defn- quiet-end
  "The first end of quiet hours after a local moment."
  [moment {:keys [to]}]
  (let [ends (t/time to)
        day (t/date moment)]
    (t/at (if (t/< (t/time moment) ends) day (t/inc day)) ends)))

(defn alert-time
  "The local yyyy-MM-ddTHH:mm to alert at: shortly from now, or after quiet hours."
  [{:keys [timezone lead-minutes quiet-hours] :or {lead-minutes 2}} now]
  (let [soon (-> (t/instant now)
                 (t/>> (t/new-duration (max 1 lead-minutes) :minutes))
                 (t/in timezone)
                 t/date-time
                 (t/truncate :minutes))
        moment (if (and quiet-hours (quiet? (t/time soon) quiet-hours))
                 (quiet-end soon quiet-hours)
                 soon)]
    (t/format (t/formatter "yyyy-MM-dd'T'HH:mm") moment)))
