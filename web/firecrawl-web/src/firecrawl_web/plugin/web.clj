(ns firecrawl-web.plugin.web
  (:require [clojure.string :as str]
            [firecrawl-web.logic.cache :as cache]
            [firecrawl-web.logic.library :as library]
            [firecrawl-web.logic.manual :as manual]
            [firecrawl-web.logic.page :as page]
            [firecrawl-web.logic.passages :as passages]
            [firecrawl-web.logic.report :as report]
            [firecrawl-web.logic.search :as search]
            [firecrawl-web.logic.site :as site]
            [firecrawl-web.logic.usage :as usage]
            [firecrawl-web.plugin.ledger :as ledger]
            [firecrawl-web.plugin.spending :as spending]
            [firecrawl-web.plugin.store :as store])
  (:import [java.net InetAddress]))

(defn allowed-address!
  "Return a web address that may be sent to the provider, refusing any other."
  [settings {:keys [addresses-of!]} address]
  (when-let [group (or (site/exclusion settings address)
                       (some #(site/network-exclusion (.getAddress ^InetAddress %))
                             (addresses-of! (site/host address))))]
    (throw (ex-info "This address is not sent to the provider; read it with the browser if you must"
                    {:reason :excluded-site :group group})))
  address)

(defn allowed-words
  "Return words to search for, refusing those that name an excluded site or address."
  [settings words]
  (when-let [group (site/exclusion-among settings words)]
    (throw (ex-info "The words name a site or address that is not sent to the provider"
                    {:reason :excluded-site :group group})))
  words)

(defn allowed-place
  "Throw the refusal for a page that led to an excluded site, or return the page."
  [settings {:keys [redirected-to] :as content}]
  (when-let [group (when redirected-to (site/exclusion settings redirected-to))]
    (throw (ex-info "The page led to a site that is excluded" {:reason :excluded-site :group group})))
  content)

(defn affordable
  "Return an address, refusing one of a site with its own price unless that is allowed."
  [settings address costly]
  (let [credits (page/site-price settings (site/host address))]
    (when (and credits (not costly))
      (throw (ex-info "This site has its own, higher price; --costly allows it"
                      {:reason :costly-site :credits credits})))
    address))

(defn with-note
  "An outcome whose text starts with the age of the copy it came from, if any."
  [{:keys [saved] :as outcome}]
  (cond-> outcome
    (:age-seconds saved) (assoc :note (report/copy-note saved))
    (:age-seconds saved) (update :text #(str (report/copy-note saved) "\n" %))))

(defn booked-copy!
  "Book an answer that came from a copy, which costs nothing, and return it."
  [{:keys [budget]} {:keys [now!]} call {:keys [saved] :as outcome}]
  (ledger/note! budget call {:outcome (if (:instead-of saved) :stale :cached)
                             :tokens-returned (usage/estimated-tokens (:text outcome))
                             :tokens-full (:tokens-full outcome)}
                (now!))
  outcome)

(defn- search-outcome
  "Search results with the text to show; saved tells about the copy they came from."
  [{:keys [results tools]} saved]
  (with-note (cond-> {:results results :text (report/results-text results tools)}
               tools (assoc :tools tools)
               saved (assoc :saved saved))))

(defn- found-in-manual!
  "Results from the saved manual of a whole site, when it holds every word asked for."
  [{rules :cache} {:keys [now!]} {:keys [query limit max-characters]} site]
  (some (fn [id]
          (when-let [{:keys [about text] :as copy} (store/fresh-copy! rules id (now!))]
            (let [{:keys [passages missing]} (passages/answering text query (* limit max-characters))]
              (when (and (seq passages) (empty? missing))
                (-> (search-outcome {:results (search/from-passages about passages limit max-characters)}
                                    {:age-seconds (cache/age-seconds copy (now!)) :manual about})
                    (assoc :note (str "From the saved manual of " about "; --fresh searches the web."))
                    (update :text #(str "From the saved manual of " about "; --fresh searches the web.\n" %)))))))
        (cache/manual-ids (store/copies! rules) (str "https://" site "/") nil)))

(defn- searched!
  "Search the web, or give the saved results of the same search."
  [settings {:keys [now!] :as effects} call {:keys [query max-characters source] :as asked} fresh]
  (let [id (cache/search-id asked)
        with-suggestions #(if (= :off (get-in settings [:alexandria :mode]))
                            (dissoc % :tools)
                            (update % :tools (partial library/suggestions settings)))
        kept! (fn [answer]
                (let [found {:results (if (= "papers" source)
                                        (search/papers answer max-characters)
                                        (search/findings answer max-characters))
                             :tools (library/offered answer)}
                      bytes (count (.getBytes (pr-str found) "UTF-8"))]
                  (store/save! (:cache settings) id
                               (merge {:kind :search :about query :bytes bytes} found) nil (now!))
                  (search-outcome (with-suggestions found) nil)))]
    (store/remembered! settings effects {:ids [id] :fresh fresh}
                       {:from-copy! (fn [copy age-seconds instead-of]
                                      (booked-copy! settings effects call
                                                    (search-outcome (with-suggestions
                                                                      (select-keys copy [:results :tools]))
                                                                    {:age-seconds age-seconds :instead-of instead-of})))
                        :ask! #(spending/paid! settings effects call (search/request asked)
                                               {:credits-used search/credits-used :outcome-of kept!})})))

(defn search!
  "Search the web, the saved results of the same search, or the manual of the only site."
  [settings effects {:keys [subject] {:keys [via limit country since until site category source fresh]} :options}]
  (let [{:keys [max-characters] :as defaults} (:search settings)
        _ (run! #(allowed-words settings %) (cons subject (map (partial str "site:") site)))
        asked (search/narrowed {:query subject
                                :limit (or limit (:limit defaults))
                                :country (or country (get-in settings [:region :search]))
                                :max-characters max-characters
                                :since since :until until :sites site :categories category :source source
                                :with-tools (not= :off (get-in settings [:alexandria :mode]))})
        [only-site & other-sites] (:sites asked)
        call {:via via :command "search" :country (:country asked) :most-credits (search/most-credits asked)}
        in-manual (when-not (or fresh since until category (nil? only-site) other-sites)
                    (found-in-manual! settings effects asked only-site))]
    (if in-manual
      (booked-copy! settings effects (assoc call :host only-site) in-manual)
      (searched! settings effects call asked fresh))))

(defn- wanted!
  "The passages of a long page about what it was opened for, if that is known."
  [{rules :cache :keys [ask]} {:keys [now!]} {:keys [url text]}]
  (when-let [question (or (passages/asked-in url)
                          (cache/question-behind rules (store/copies! rules) url (now!)))]
    (-> (passages/answering text question (:max-characters ask))
        (update :passages (partial mapv #(dissoc % :source)))
        (assoc :question question))))

(defn- page-outcome!
  "A page with the text to show; saved tells about its copy, if it has one."
  [settings effects {:keys [text] :as content} {:keys [file] :as saved}]
  (with-note (cond-> {:page (select-keys content [:url :title :text :redirected-to])
                      :text (report/page-text content {:file file
                                                       :inline-characters (get-in settings [:page :inline-characters])
                                                       :found (wanted! settings effects content)})
                      :tokens-full (usage/estimated-tokens text)}
               saved (assoc :saved saved))))

(defn- reading
  "What the ledger notes about reading a page from one country."
  [{:keys [via command]} {:keys [url country] :as asked}]
  {:via via :command command :host (site/host url) :country country :pages 1
   :most-credits (page/most-credits asked)})

(defn- read-from!
  "Read a page as seen from one country and keep it; a refusal is returned, not thrown."
  [settings {:keys [now!] :as effects} {:keys [show] :as purpose} {:keys [url country] :as asked}]
  (try
    (spending/paid! settings effects (reading purpose asked) (page/request asked)
                    {:credits-used page/credits-used
                     :outcome-of
                     (fn [answer]
                       (let [{:keys [text] :as content} (allowed-place settings (page/content url answer))
                             entry (merge {:kind :page :about url :host (site/host url) :country country
                                           :bytes (count (.getBytes ^String text "UTF-8"))}
                                          (select-keys content [:title :redirected-to]))
                             file (store/save! (:cache settings) (cache/page-id asked) entry text (now!))]
                         (show content (when file {:file file}))))})
    (catch clojure.lang.ExceptionInfo refusal
      {:refusal refusal})))

(defn- read-from-any!
  "Read a page from the first country that can open it."
  [settings effects purpose asked countries]
  (loop [[from & others] countries]
    (let [{:keys [refusal] :as outcome} (read-from! settings effects purpose (assoc asked :country from))]
      (cond
        (nil? refusal) outcome
        (and others (page/another-country-may-help? (ex-data refusal))) (recur others)
        :else (throw refusal)))))

(defn- page!
  "A page or its saved copy, shown the way its purpose asks for."
  [settings effects {:keys [show] :as purpose} {:keys [url fresh] :as asked} countries]
  (store/remembered! settings effects
                     {:ids (mapv #(cache/page-id (assoc asked :country %)) countries) :fresh fresh}
                     {:from-copy! (fn [{:keys [file country] :as copy} age-seconds instead-of]
                                    (booked-copy! settings effects (reading purpose (assoc asked :country country))
                                                  (show (allowed-place
                                                         settings
                                                         (merge {:url url}
                                                                (select-keys copy [:title :text :redirected-to])))
                                                        {:file file :age-seconds age-seconds
                                                         :instead-of instead-of})))
                      :ask! #(read-from-any! settings effects purpose asked countries)}))

(defn- countries
  "The countries to read from: the one asked for, or those configured."
  [settings country]
  (if country [country] (get-in settings [:region :read])))

(defn read!
  "Read one page, or give its saved copy."
  [settings effects {:keys [subject] {:keys [via country links fresh max-pages costly]} :options}]
  (page! settings effects
         {:via via :command "read" :show (partial page-outcome! settings effects)}
         {:url (affordable settings (allowed-address! settings effects subject) costly) :links links :fresh fresh
          :site-price (page/site-price settings (site/host subject))
          :max-pages (or max-pages (get-in settings [:page :max-pages]))}
         (countries settings country)))

(defn- passages-outcome
  "The passages of a text that answer a question; saved tells about its copy."
  [{:keys [question max-characters]} {:keys [text] :as content} saved]
  (let [found (merge (select-keys content [:url :title :redirected-to])
                     (passages/answering text question max-characters))]
    (with-note (cond-> (assoc found
                              :text (report/passages-text (assoc found :file (:file saved)))
                              :tokens-full (usage/estimated-tokens text))
                 saved (assoc :saved saved)))))

(defn- answered-by-manual!
  "Passages from a saved manual that is, or holds, the page asked about."
  [{rules :cache :as settings} {:keys [now!] :as effects} call question {:keys [url only-from]}]
  (some (fn [id]
          (when-let [{:keys [file text about] :as copy} (store/fresh-copy! rules id (now!))]
            (when-let [part (if (site/under? url about) text (passages/of-page text (manual/plain-address url)))]
              (booked-copy! settings effects call
                            (passages-outcome question {:url url :title "Saved manual" :text part}
                                              {:file file :age-seconds (cache/age-seconds copy (now!))})))))
        (cache/manual-ids (store/copies! rules) url only-from)))

(defn- picked-by-provider!
  "The passages of a page that the provider picks, which costs more and is not kept."
  [settings effects call question {:keys [url] :as asked}]
  (spending/paid! settings effects call (page/highlights-request (merge asked question))
                  {:credits-used page/credits-used
                   :outcome-of (fn [answer]
                                 (let [highlights (page/highlights url answer)]
                                   (allowed-place settings
                                                  (page/content url (assoc-in answer [:data :markdown] highlights)))
                                   {:url url :highlights highlights :text (report/highlights-text url highlights)}))}))

(defn ask!
  "Return the passages of a page or saved manual that answer a question."
  [settings effects {:keys [subject] {:keys [via about max-chars country remote fresh costly]} :options}]
  (let [url (affordable settings (allowed-address! settings effects subject) costly)
        question {:question about :max-characters (or max-chars (get-in settings [:ask :max-characters]))}
        [from :as from-countries] (countries settings country)
        asked {:url url :country from :fresh fresh :max-pages (get-in settings [:page :max-pages])
               :site-price (page/site-price settings (site/host url))}
        purpose {:via via :command "ask"
                 :show (fn [content saved]
                         (-> (passages-outcome question content saved)
                             (update :passages (partial mapv #(dissoc % :source)))))}
        call (reading purpose asked)]
    (if remote
      (picked-by-provider! settings effects (update call :most-credits + 4) question asked)
      (or (when-not fresh
            (answered-by-manual! settings effects call question {:url url :only-from country}))
          (page! (assoc-in settings [:cache :min-bytes] nil) effects purpose asked from-countries)))))

(defn cache!
  "List the saved copies, or clear them, all or those of some sites."
  [{rules :cache} {:keys [now!]} {:keys [subject] {:keys [site]} :options}]
  (if (= "clear" subject)
    (let [cleared (store/clear! rules site)]
      {:cleared cleared :text (str "Cleared " cleared " saved copies.")})
    (let [copies (store/listed! rules site (now!))]
      {:copies copies :text (str/join "\n" (report/copies-lines copies))})))
