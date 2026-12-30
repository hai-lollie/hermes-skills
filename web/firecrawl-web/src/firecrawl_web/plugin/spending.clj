(ns firecrawl-web.plugin.spending
  (:require [firecrawl-web.logic.balance :as balance]
            [firecrawl-web.logic.usage :as usage]
            [firecrawl-web.plugin.api :as api]
            [firecrawl-web.plugin.ledger :as ledger]
            [firecrawl-web.plugin.secret :as secret]
            [firecrawl-web.plugin.slots :as slots])
  (:import [java.time Duration]))

(defn- remaining!
  "The credits that remain, asked of the provider when the known balance is old."
  [{:keys [budget] :as settings} effects api-key at]
  (or (ledger/known-balance! budget at)
      (let [{:keys [remaining]} (balance/balance (api/call! settings effects api-key balance/request))]
        (ledger/remember-balance! budget remaining at)
        remaining)))

(defn- keep-above-floor!
  "Refuse a call that could take the balance below the floor, when there is one."
  [{{:keys [credit-floor]} :budget :as settings} effects api-key at most-credits]
  (when credit-floor
    (let [remaining (remaining! settings effects api-key at)]
      (when (< (- remaining most-credits) credit-floor)
        (throw (ex-info "The credit balance is too close to its floor"
                        {:reason :credit-floor :floor credit-floor :remaining remaining :needed most-credits}))))))

(defn- booking-on-refusal!
  "Do one step of a call; when it is refused, book the call as failed and refuse too."
  [settle! credits-on step!]
  (try
    (step!)
    (catch clojure.lang.ExceptionInfo refusal
      (settle! {:outcome :failed :credits (credits-on (ex-data refusal))})
      (throw refusal))))

(defn- credits-of-refusal
  "None when the provider itself says that a request failed; nil when nobody can tell."
  [{:keys [reason status message]}]
  (when (or (#{:rate-limited :terms-required} reason)
            (and (= :provider-refused reason) (or message (< status 500))))
    0))

(defn- booked!
  "Reserve the credits of a call, make it, book its real cost and return its outcome."
  [{:keys [budget]} {:keys [now!]} ask! call request {:keys [credits-used complete! outcome-of]}]
  (let [started (now!)
        call-id (ledger/reserve! budget call started)
        settle! #(ledger/settle! budget call-id
                                 (assoc % :duration-ms (.toMillis (Duration/between started (now!)))))
        accepted (booking-on-refusal! settle!
                                      credits-of-refusal
                                      (fn [] (ask! request)))
        answer (booking-on-refusal! settle! (constantly nil) (fn [] (if complete! (complete! ask! accepted) accepted)))
        told (credits-used answer)
        credits (when (nat-int? told) told)
        outcome (booking-on-refusal! settle! (constantly credits) (fn [] (outcome-of answer)))]
    (settle! {:outcome :ok
              :credits credits
              :tokens-returned (usage/estimated-tokens (:text outcome))
              :tokens-full (:tokens-full outcome)})
    outcome))

(defn paid!
  "Make one paid call within the budget, and within the pages the account may read at once."
  [settings {:keys [now!] :as effects} {:keys [most-credits pages] :as call} request handling]
  (let [api-key (secret/api-key! settings)
        ask! #(api/call! settings effects api-key %)]
    (keep-above-floor! settings effects api-key (now!) most-credits)
    (if pages
      (slots/with-places! settings effects ask! pages
        #(booked! settings effects ask! call (if (fn? request) (request %) request) handling))
      (booked! settings effects ask! call request handling))))
