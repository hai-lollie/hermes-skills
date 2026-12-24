(ns email-reader.fake-mail
  (:require [clojure.data.json :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def ^:private script
  "A stand-in mail CLI: logs argv, answers the staged reply for the call, exits as staged."
  (str/join "\n"
            ["#!/bin/sh"
             "here=$(dirname \"$0\")"
             "printf '%s\\n' \"$*\" >> \"$here/calls.log\""
             "case \"$1\" in"
             "  envelope) reply=search-1; prev=''; for arg in \"$@\"; do"
             "      [ \"$prev\" = '--page-token' ] && reply=\"search-$arg\"; prev=\"$arg\"; done ;;"
             "  message) for arg in \"$@\"; do reply=\"read-$arg\"; done ;;"
             "  attachment) reply=attachment ;;"
             "  flag) reply=flag ;;"
             "esac"
             "if [ -f \"$here/$reply.failures\" ] && [ \"$(cat \"$here/$reply.failures\")\" -gt 0 ]; then"
             "  echo $(( $(cat \"$here/$reply.failures\") - 1 )) > \"$here/$reply.failures\""
             "  echo 'IMAP server closed the connection' >&2; exit 1"
             "fi"
             "cat \"$here/$reply.json\""
             "[ -f \"$here/$reply.exit\" ] && exit \"$(cat \"$here/$reply.exit\")\""
             "exit 0"
             ""]))

(defn fake-mail-command!
  "Install the stand-in mail CLI in the workspace and answer its path."
  [workspace]
  (let [command (io/file workspace "fake-himalaya")]
    (spit command script)
    (.setExecutable command true true)
    (str command)))

(defn stage-reply!
  "Stage the JSON the stand-in answers for one call name, optionally with an exit status."
  ([workspace call-name payload]
   (stage-reply! workspace call-name payload 0))
  ([workspace call-name payload exit-status]
   (spit (io/file workspace (str call-name ".json")) (json/write-str payload))
   (when-not (zero? exit-status)
     (spit (io/file workspace (str call-name ".exit")) (str exit-status)))))

(defn stage-failures!
  "Make the stand-in fail the named call this many times before answering it."
  [workspace call-name failures]
  (spit (io/file workspace (str call-name ".failures")) (str failures)))

(defn calls
  "The argv lines the stand-in received, in order."
  [workspace]
  (let [log (io/file workspace "calls.log")]
    (if (.exists log) (str/split-lines (slurp log)) [])))
