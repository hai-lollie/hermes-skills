(ns newsletter-unsubscribe.logic.subscription
  (:require [clojure.string :as str])
  (:import [java.net URI]
           [org.jsoup Jsoup]))

(def ^:private longest-url
  "The longest link accepted, the usual limit of web servers."
  8192)

(defn- https-url
  "Return a normalized HTTPS URL, or nil when it is unsafe, overlong or carries credentials."
  [candidate]
  (try
    (when (<= (count candidate) longest-url)
      (let [uri (URI. candidate)]
        (when (and (= "https" (str/lower-case (or (.getScheme uri) "")))
                   (.getHost uri)
                   (nil? (.getRawUserInfo uri)))
          (str uri))))
    (catch Exception _ nil)))

(defn- overlong-https?
  "True for an HTTPS link refused for its length, which hides no other link."
  [candidate]
  (and (< longest-url (count candidate))
       (boolean (re-find #"(?i)^https://" candidate))))

(defn- unsubscribe-anchor?
  "Check whether an anchor's visible text carries unsubscribe wording."
  [locales anchor]
  (some (fn [{:keys [unsubscribe-patterns]}]
          (some #(re-find (re-pattern %) (.text anchor)) unsubscribe-patterns))
        locales))

(defn- plain-body-link
  "Extract an HTTPS URL directly identified by localized unsubscribe text."
  [locales body]
  (let [document (Jsoup/parse (or body ""))
        anchors (.select document "a[href]")
        unsafe-anchor? (some (fn [anchor]
                               (and (unsubscribe-anchor? locales anchor)
                                    (nil? (https-url (.attr anchor "href")))
                                    (not (overlong-https? (.attr anchor "href")))))
                             anchors)]
    (when-not unsafe-anchor?
      (doseq [anchor anchors]
        (.after anchor " | ")
        (.remove anchor))
      (let [plain-body (.text document)]
        (->> locales
             (mapcat :unsubscribe-patterns)
             (keep (fn [pattern]
                     (let [label-pattern
                           (re-pattern
                            (str "(?is)(?:" pattern ")\\s*(?::|[-–—]|here\\s*:?)?\\s*"))
                           matcher (re-matcher label-pattern plain-body)]
                       (when (.find matcher)
                         (let [candidates (subs plain-body (.end matcher))]
                           (->> (str/split candidates #",\s+")
                                (take-while #(not (str/includes? % "|")))
                                (some (fn [segment]
                                        (when-let [[_ candidate] (re-find #"^\s*(https://[^\s<>\"']+)" segment)]
                                          (when-let [url (https-url (str/replace candidate #"[).,;]+$" ""))]
                                            {:url url :source :body}))))))))))
             first)))))

(defn- anchor-body-link
  "Extract an HTTPS URL from a real anchor with localized link text."
  [locales body]
  (->> (.select (Jsoup/parse (or body "")) "a[href]")
       (keep (fn [anchor]
               (when (unsubscribe-anchor? locales anchor)
                 (when-let [url (https-url (.attr anchor "href"))]
                   {:url url :source :body}))))
       first))

(defn from-message
  "Find a verified HTTPS unsubscribe link in one normalized message."
  [locales {:keys [headers body]}]
  (or (some->> (get headers "list-unsubscribe")
               (re-seq #"<([^>]+)>")
               (map second)
               (some https-url)
               (hash-map :url)
               (#(assoc % :source :list-unsubscribe)))
      (anchor-body-link locales body)
      (plain-body-link locales body)))
