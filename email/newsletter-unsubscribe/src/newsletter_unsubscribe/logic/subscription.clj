(ns newsletter-unsubscribe.logic.subscription
  (:require [clojure.string :as str])
  (:import [java.net URI]
           [org.jsoup Jsoup]))

(defn- https-url
  "Return a normalized HTTPS URL, or nil for unsafe candidates."
  [candidate]
  (try
    (let [uri (URI. (str/replace candidate "&amp;" "&"))]
      (when (and (= "https" (str/lower-case (or (.getScheme uri) "")))
                 (.getHost uri))
        (str uri)))
    (catch Exception _ nil)))

(defn- plain-body-link
  "Extract an HTTPS URL following localized unsubscribe text."
  [locales body]
  (let [plain-body (.text (Jsoup/parse (or body "")))]
    (->> locales
         (mapcat :unsubscribe-patterns)
         (keep (fn [pattern]
                 (let [link-pattern (re-pattern
                                     (str "(?is)(?:" pattern ").{0,200}?(https://[^\\s<>\"']+)"))]
                   (when-let [[_ candidate] (re-find link-pattern plain-body)]
                     (when-let [url (https-url (str/replace candidate #"[).,;]+$" ""))]
                       {:url url :source :body})))))
         first)))

(defn- anchor-body-link
  "Extract an HTTPS URL from a real anchor with localized link text."
  [locales body]
  (->> (.select (Jsoup/parse (or body "")) "a[href]")
       (keep (fn [anchor]
               (when (some (fn [{:keys [unsubscribe-patterns]}]
                             (some #(re-find (re-pattern %) (.text anchor)) unsubscribe-patterns))
                           locales)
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
