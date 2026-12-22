(ns obsidian.logic.pointers
  (:require [clojure.string :as str])
  (:import [java.nio.file Paths]
           [java.time LocalDate]
           [java.time.format DateTimeParseException]))

(defn note-path? [path]
  (boolean
   (and (string? path)
        (str/ends-with? path ".md")
        (not (str/starts-with? path "/"))
        (not (str/includes? path "\\"))
        (every? #(not (contains? #{"" "." ".."} %))
                (str/split path #"/" -1)))))

(defn private-note? [path private-directories]
  (boolean
   (and (note-path? path)
        (some (fn [directory]
                (let [prefix (str (str/replace directory #"/+$" "") "/")]
                  (str/starts-with? path prefix)))
              private-directories))))

(defn- valid-date? [value]
  (and (string? value)
       (try
         (LocalDate/parse value)
         true
         (catch DateTimeParseException _
           false))))

(defn pointer-line [{:keys [topic date path]}]
  (when-not (and (string? topic) (not (str/blank? topic)))
    (throw (ex-info "Pointer topic must be a non-blank string" {:topic topic})))
  (when-not (valid-date? date)
    (throw (ex-info "Pointer date must be an ISO calendar date" {:date date})))
  (when-not (note-path? path)
    (throw (ex-info "Pointer path must be a vault-relative Markdown note" {:path path})))
  (when (or (str/includes? topic "|")
            (str/includes? topic "\n")
            (str/includes? topic "\r")
            (str/includes? path "|")
            (str/includes? path "\n")
            (str/includes? path "\r"))
    (throw (ex-info "Pointer fields cannot contain record delimiters"
                    {:topic topic :path path})))
  (format "- %s | %s | %s" (str/trim topic) date path))

(defn resolve-note-path [vault path]
  (when-not (and (string? vault)
                 (not (str/blank? vault))
                 (.isAbsolute (Paths/get vault (make-array String 0))))
    (throw (ex-info "Vault root must be an absolute path" {:vault vault})))
  (when-not (note-path? path)
    (throw (ex-info "Note must be a vault-relative Markdown path" {:path path})))
  (str (.normalize (Paths/get vault (into-array String [path])))))
