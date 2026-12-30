(ns firecrawl-web.logic.page
  (:require [clojure.string :as str]
            [firecrawl-web.logic.site :as site]))

(defn request
  "What to ask the provider for the text of one page, without images."
  [{:keys [url country max-pages links fresh]}]
  {:method :post
   :path "/scrape"
   :body (cond-> {:url url
                  :formats [{:type "markdown" :includeLinks (boolean links) :includeImages false}]
                  :location {:country country}
                  :parsers [{:type "pdf" :maxPages max-pages}]
                  :storeInCache false}
           fresh (assoc :maxAge 0))})

(defn highlights-request
  "What to ask the provider for the passages of a page that answer a question."
  [{:keys [question max-characters] :as asked}]
  (assoc-in (request asked) [:body :formats]
            [{:type "highlights" :query question :maxCharacters max-characters}]))

(defn site-price
  "The credits a page costs on a site with its own price, by the closest rule; else nil."
  [{:keys [costly-sites]} host]
  (->> costly-sites
       (filter (fn [[named _]] (site/of-site? host named)))
       (sort-by (comp count key))
       last
       second))

(defn most-credits
  "The highest cost of a page: a credit for every document page, or the price of its site."
  [{:keys [max-pages site-price]}]
  (max max-pages (or site-price max-pages)))

(defn credits-used
  "The credits the provider says a page used; nil when it does not say."
  [answer]
  (let [credits (get-in answer [:data :metadata :creditsUsed])]
    (when (nat-int? credits)
      credits)))

(defn- title-of
  "The title of a page, or the first one when it names several."
  [{:keys [title]}]
  (str/trim (str (if (sequential? title) (first title) title))))

(defn- plain
  "An address without its fragment and final slash."
  [address]
  (str/replace (str address) #"/*(?:#.*)?$" ""))

(defn content
  "The title and text of a page that was read, refusing an error page or an empty one."
  [url answer]
  (let [{:keys [markdown metadata]} (:data answer)
        {status :statusCode found-at :url} metadata]
    (when (and status (<= 400 status))
      (throw (ex-info "The site answered with an error page" {:reason :page-error :status status})))
    (when (str/blank? markdown)
      (throw (ex-info "The page held no text" {:reason :empty-page})))
    (cond-> {:url url :title (title-of metadata) :text (str/trim markdown)}
      (and found-at (not= (plain url) (plain found-at))) (assoc :redirected-to found-at))))

(defn highlights
  "The passages the provider picked, refusing an error page or an empty answer."
  [url answer]
  (:text (content url (assoc-in answer [:data :markdown] (get-in answer [:data :highlights])))))

(defn another-country-may-help?
  "Tell whether a page that was refused may open for visitors from another country."
  [{:keys [reason status]}]
  (case reason
    :provider-refused (or (= 408 status) (<= 500 status))
    :page-error (contains? #{403 451} status)
    false))
