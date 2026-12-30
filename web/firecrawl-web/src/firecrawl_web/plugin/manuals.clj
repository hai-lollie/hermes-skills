(ns firecrawl-web.plugin.manuals
  (:require [firecrawl-web.logic.cache :as cache]
            [firecrawl-web.logic.manual :as manual]
            [firecrawl-web.logic.page :as page]
            [firecrawl-web.logic.report :as report]
            [firecrawl-web.logic.site :as site]
            [firecrawl-web.plugin.spending :as spending]
            [firecrawl-web.plugin.store :as store]
            [firecrawl-web.plugin.web :as web])
  (:import [java.time Instant]))

(defn- outcome
  "What is told about a saved manual."
  [{:keys [about pages skipped text file]} age]
  (let [described {:url about :pages pages :skipped skipped :characters (count text) :file file}]
    (web/with-note {:manual described
                    :text (report/manual-text described text)
                    :saved (assoc age :file file)})))

(defn- kept!
  "Save the text of a manual and tell about it, refusing one without a readable page."
  [{rules :cache} {:keys [now!]} {:keys [url country]} {:keys [text pages] :as joined}]
  (when (zero? pages)
    (throw (ex-info "No page of the manual could be read" {:reason :empty-page})))
  (let [entry (merge {:kind :manual :about url :host (site/host url) :country country
                      :bytes (count (.getBytes ^String text "UTF-8"))}
                     (select-keys joined [:pages :skipped]))
        file (store/save! rules (cache/manual-id url country) entry text (now!))]
    (when-not file
      (throw (ex-info "The manual could not be saved" {:reason :cache-unavailable})))
    (outcome (assoc entry :text text :file file) nil)))

(defn- complete-text!
  "Save the one text a site may publish of all its documentation; nil when it has none."
  [settings effects call {:keys [url country] :as asked}]
  (when-let [address (manual/complete-text-address url)]
    (try
      (spending/paid! settings effects (assoc call :most-credits 1 :pages 1)
                      (page/request {:url address :country country :max-pages 1})
                      {:credits-used page/credits-used
                       :outcome-of (fn [answer]
                                     (when-not (manual/complete-text? answer)
                                       (throw (ex-info "The site publishes no complete text" {:reason :no-such-text})))
                                     (kept! settings effects asked
                                            {:text (:text (web/allowed-place settings (page/content address answer)))
                                             :pages 1 :skipped 0}))})
      (catch clojure.lang.ExceptionInfo refusal
        (when-not (#{:no-such-text :page-error :empty-page :provider-refused :excluded-site}
                   (:reason (ex-data refusal)))
          (throw refusal))))))

(defn- listed!
  "The addresses of a manual's pages."
  [settings effects call {:keys [url]}]
  (:addresses (spending/paid! settings effects (assoc call :most-credits 1) (manual/list-request url)
                              {:credits-used (constantly 1)
                               :outcome-of #(hash-map :addresses (manual/addresses settings url %))})))

(defn- one-page!
  "Save a manual that is a single page."
  [settings effects call {:keys [url country] :as asked}]
  (spending/paid! settings effects (assoc call :most-credits 1 :pages 1)
                  (page/request {:url url :country country :max-pages 1})
                  {:credits-used page/credits-used
                   :outcome-of #(kept! settings effects asked
                                       (manual/joined settings [url]
                                                      [(assoc-in (:data %) [:metadata :sourceURL] url)]))}))

(defn- progress!
  "Ask how a batch is doing; a question that finds no answer is asked again later."
  [ask! path]
  (try
    (ask! {:method :get :path path})
    (catch clojure.lang.ExceptionInfo refusal
      (if (#{:provider-unreachable :rate-limited} (:reason (ex-data refusal)))
        {:status "scraping"}
        (throw refusal)))))

(defn- cancel!
  "Stop a batch, so that it costs no more."
  [ask! path]
  (try
    (ask! {:method :delete :path path})
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn- all-documents!
  "Every page of a finished batch, which may come in several answers."
  [{:keys [api-url]} ask! {:keys [creditsUsed] :as finished}]
  (loop [{:keys [data] :as answer} finished
         documents []]
    (let [documents (into documents data)]
      (if-let [path (manual/next-path api-url answer)]
        (recur (ask! {:method :get :path path}) documents)
        {:creditsUsed creditsUsed :documents documents}))))

(defn- completed!
  "Wait until a batch is complete, stopping one that fails or takes too long."
  [{{:keys [max-wait-ms]} :manual} {:keys [now! sleep!]} ask! path]
  (let [deadline (.plusMillis ^Instant (now!) max-wait-ms)]
    (try
      (loop []
        (sleep! manual/poll-ms)
        (let [{:keys [status] :as answer} (progress! ask! path)]
          (cond
            (= "completed" status) answer
            (and (= "scraping" status) (.isBefore ^Instant (now!) deadline)) (recur)
            :else (throw (ex-info "The provider did not finish reading the manual" {:reason :manual-not-finished})))))
      (catch clojure.lang.ExceptionInfo refusal
        (cancel! ask! path)
        (throw refusal)))))

(defn- finished!
  "Wait until a batch is ready and return its pages."
  [settings effects ask! started]
  (all-documents! settings ask! (completed! settings effects ask! (manual/batch-path started))))

(defn- every-page!
  "Save a manual of several pages."
  [settings effects call {:keys [country] :as asked} addresses]
  (spending/paid! settings effects (assoc call :most-credits (count addresses) :pages (count addresses))
                  (partial manual/pages-request addresses country)
                  {:complete! (partial finished! settings effects)
                   :credits-used :creditsUsed
                   :outcome-of #(kept! settings effects asked (manual/joined settings addresses (:documents %)))}))

(defn- downloaded!
  "Save a manual the cheapest way its site allows, refusing one that costs too much."
  [settings effects call asked most-pages]
  (or (complete-text! settings effects call asked)
      (let [addresses (listed! settings effects call asked)
            pages (count addresses)]
        (when (< most-pages pages)
          (throw (ex-info "The manual costs more credits than allowed; --max-pages raises the limit"
                          {:reason :manual-too-large :pages pages :limit most-pages})))
        (if (= 1 pages)
          (one-page! settings effects call asked)
          (every-page! settings effects call asked addresses)))))

(defn manual!
  "Save every page below an address as one text, or tell about the saved one."
  [{rules :cache :as settings} effects {:keys [subject] {:keys [via country fresh max-pages]} :options}]
  (let [url (manual/plain-address (web/affordable settings (web/allowed-address! settings effects subject) false))
        asked {:url url :country (or country (first (get-in settings [:region :read])))}
        call {:via via :command "manual" :host (site/host url) :country (:country asked)}]
    (when-not (cache/worth-saving? rules {:kind :manual :host (site/host url)})
      (throw (ex-info "A manual needs the cache, which is switched off" {:reason :cache-off})))
    (store/remembered! settings effects {:ids [(cache/manual-id url (:country asked))] :fresh fresh}
                       {:from-copy! (fn [copy age-seconds instead-of]
                                      (web/booked-copy! settings effects call
                                                        (outcome copy {:age-seconds age-seconds
                                                                       :instead-of instead-of})))
                        :ask! #(downloaded! settings effects call asked
                                            (or max-pages (get-in settings [:manual :max-credits])))})))
