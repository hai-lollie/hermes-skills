(ns firecrawl-web.logic.manual
  (:require [clojure.string :as str]
            [firecrawl-web.logic.page :as page]
            [firecrawl-web.logic.site :as site])
  (:import [java.net URI]))

(def poll-ms
  "How long to wait before asking again whether the pages are ready."
  5000)

(defn plain-address
  "An address without its fragment and final slash."
  [address]
  (-> address (str/replace #"#.*$" "") (str/replace #"/+$" "")))

(defn complete-text-address
  "Where a site may publish all its documentation as one text; nil below its root."
  [address]
  (let [uri (URI. (plain-address address))]
    (when (and (str/blank? (.getRawPath uri)) (nil? (.getRawQuery uri)))
      (str uri "/llms-full.txt"))))

(defn complete-text?
  "Tell whether an answer is a text file, and not a web page that came in its place."
  [answer]
  (boolean (re-find #"^text/(?:plain|markdown)\b" (str (get-in answer [:data :metadata :contentType])))))

(defn list-request
  "What to ask the provider for the addresses below one."
  [address]
  {:method :post
   :path "/map"
   :body {:url address :limit 5000 :sitemap "include" :includeSubdomains false :ignoreQueryParameters true}})

(def ^:private not-a-page
  "Endings of files that hold no readable text, or cost a credit for every page."
  #"(?i)\.(?:png|jpe?g|gif|svg|webp|ico|pdf|zip|t?gz|css|js|json|xml|rss|atom|mp[34]|woff2?)$")

(defn addresses
  "The pages of a manual: those listed below its address that may be read, each once."
  [site-rules about {:keys [links]}]
  (let [listed (into #{(plain-address about)}
                     (comp (keep :url)
                           (map plain-address)
                           (filter #(site/under? about %))
                           (remove #(re-find not-a-page %))
                           (remove #(site/exclusion site-rules %)))
                     links)]
    (vec (sort (remove #(and (str/ends-with? % ".md") (listed (subs % 0 (- (count %) 3)))) listed)))))

(defn pages-request
  "What to ask the provider for the text of several pages, some of them at once."
  [addresses country at-once]
  {:method :post
   :path "/batch/scrape"
   :body (-> (:body (page/request {:country country :max-pages 1}))
             (dissoc :url)
             (assoc :urls addresses :maxConcurrency at-once))})

(defn batch-path
  "Where the provider tells about a batch it accepted."
  [{:keys [id]}]
  (if (re-matches #"[0-9A-Za-z-]+" (str id))
    (str "/batch/scrape/" id)
    (throw (ex-info "The provider did not say how to follow the batch" {:reason :unexpected-answer}))))

(defn next-path
  "Where the rest of an answer is; nil at its end, refused when it is not the provider's."
  [api-url {more :next}]
  (when more
    (if (str/starts-with? more (str api-url "/batch/scrape/"))
      (subs more (count api-url))
      (throw (ex-info "The provider pointed to another place for the rest" {:reason :unexpected-answer})))))

(defn- readable-page
  "The text of one page below the line that names it; nil when it may not or cannot be read."
  [site-rules address document]
  (try
    (let [{:keys [title text redirected-to]} (page/content address {:data document})]
      (when-not (and redirected-to (site/exclusion site-rules redirected-to))
        (str "<!-- source: " address " -->\n\n"
             (when-not (str/starts-with? text "#") (str "# " title "\n\n"))
             (str/replace text #"<!--\s*source:" "<!-- origin:"))))
    (catch clojure.lang.ExceptionInfo _ nil)))

(defn joined
  "Pages as one text in the order of their addresses, with how many could not be read."
  [site-rules addresses documents]
  (let [by-address (into {} (map (juxt (comp :sourceURL :metadata) identity)) documents)
        texts (keep #(readable-page site-rules % (by-address %)) addresses)]
    {:text (str/join "\n\n" texts)
     :pages (count texts)
     :skipped (- (count addresses) (count texts))}))
