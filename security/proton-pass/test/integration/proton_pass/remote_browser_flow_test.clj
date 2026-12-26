(ns proton-pass.remote-browser-flow-test
  (:require [clojure.string :as str]
            [proton-pass.logic.remote-browser :as logic]
            [proton-pass.loopback :as loopback]
            [proton-pass.plugin.remote-browser :as remote-browser]
            [proton-pass.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]])
  (:import [java.nio.file Files Path]
           [java.nio.file.attribute FileAttribute]))

(defn- listening-workspace!
  "Create a workspace for address files beside a loopback listener that counts the dials it gets."
  []
  {:workspace (workspace/workspace!) :listener (loopback/dial-counting-server!)})

(defn- release!
  "Stop the listener and delete the workspace."
  [{:keys [listener] :as state}]
  ((:stop! listener))
  (workspace/delete-workspace! state))

(defn- reach!
  "Ask for a target of the browser an address file names; report the refusal and any repeated address."
  [remote-settings address-file]
  (try
    (remote-browser/with-target! remote-settings address-file first (constantly :worked))
    (catch clojure.lang.ExceptionInfo refusal
      {:refusal (ex-data refusal)
       :address-repeated? (str/includes? (pr-str (Throwable->map refusal)) "synthetic-token")})))

(defn- padded-to-the-limit
  "Follow text with spaces up to the most bytes an address file may hold."
  [text]
  (apply str text (repeat (- logic/address-file-limit (count text)) " ")))

(defflow a-private-address-file-on-a-listed-host-is-dialled-flow
  {:init listening-workspace! :cleanup release!}
  (flow/flow "given a private file of the largest size naming a listed host, that address is dialled, not repeated"
             [{:keys [workspace listener]} (flow/get-state identity)
              outcome (flow/invoke
                       #(assoc (reach! {:hosts ["browsers.example" "127.0.0.1"]}
                                       (workspace/file! workspace "browser" "rw-------"
                                                        (padded-to-the-limit
                                                         (str "wss://127.0.0.1:" (:port listener)
                                                              "/cdp?token=synthetic-token\n"))))
                               :dialled? (pos? @(:dials listener))))]
             (match? {:refusal {:reason :browser-unreachable} :address-repeated? false :dialled? true}
                     outcome)))

(defn- refused
  "The expected report of a refusal that keeps the address to itself."
  [refusal]
  {:refusal refusal :address-repeated? false})

(defflow anything-but-a-private-file-naming-a-listed-wss-host-opens-no-connection-flow
  {:init listening-workspace! :cleanup release!}
  (flow/flow "every refusal comes before any connection, and none repeats the address"
             [{:keys [workspace listener]} (flow/get-state identity)
              :let [address (str "wss://127.0.0.1:" (:port listener) "/cdp?token=synthetic-token")
                    listed {:hosts ["127.0.0.1"]}]
              refusals (flow/invoke
                        #(let [private (workspace/file! workspace "private" "rw-------" address)
                               link (Path/of workspace (into-array String ["link"]))]
                           (Files/createSymbolicLink link (Path/of private (make-array String 0))
                                                     (make-array FileAttribute 0))
                           {:host-not-listed (reach! {:hosts ["browsers.example"]} private)
                            :no-hosts-configured (reach! nil private)
                            :settings-a-list (reach! '("127.0.0.1" "browsers.example" "cloud.example") private)
                            :settings-a-vector (reach! ["127.0.0.1"] private)
                            :settings-a-host (reach! "127.0.0.1" private)
                            :one-byte-too-large
                            (reach! listed (workspace/file! workspace "large" "rw-------"
                                                            (str (padded-to-the-limit address) " ")))
                            :in-a-directory-others-write
                            (reach! listed (workspace/file! (workspace/directory! workspace "shared" "rwxrwxrwx")
                                                            "address" "rw-------" address))
                            :in-a-directory-the-group-writes
                            (reach! listed (workspace/file! (workspace/directory! workspace "team" "rwxrwx---")
                                                            "address" "rw-------" address))
                            :group-can-read (reach! listed (workspace/file! workspace "group" "rw-r-----" address))
                            :others-can-read (reach! listed (workspace/file! workspace "others" "rw----r--" address))
                            :symbolic-link (reach! listed (str link))
                            :directory (reach! listed workspace)
                            :missing (reach! listed (str workspace "/absent"))
                            :not-a-path (reach! listed 42)
                            :cut-inside-a-character
                            (reach! listed (workspace/file! workspace "cut" "rw-------"
                                                            (byte-array (concat (.getBytes address "UTF-8")
                                                                                [(unchecked-byte 0xC3)]))))
                            :impossible-path (reach! listed (str workspace "/nul\u0000byte"))
                            :plain-socket (reach! listed (workspace/file! workspace "plain" "rw-------"
                                                                          (str/replace address "wss:" "ws:")))}))
              dials (flow/invoke #(deref (:dials listener)))]
             (match? {:refusals {:host-not-listed (refused {:reason :remote-browser-not-allowed :host "127.0.0.1"})
                                 :no-hosts-configured (refused {:reason :remote-browser-not-allowed})
                                 :settings-a-list (refused {:reason :remote-browser-not-allowed})
                                 :settings-a-vector (refused {:reason :remote-browser-not-allowed})
                                 :settings-a-host (refused {:reason :remote-browser-not-allowed})
                                 :one-byte-too-large (refused {:reason :invalid-remote-browser})
                                 :in-a-directory-others-write (refused {:reason :remote-browser-file-not-private})
                                 :in-a-directory-the-group-writes (refused {:reason :remote-browser-file-not-private})
                                 :group-can-read (refused {:reason :remote-browser-file-not-private})
                                 :others-can-read (refused {:reason :remote-browser-file-not-private})
                                 :symbolic-link (refused {:reason :remote-browser-file-not-private})
                                 :directory (refused {:reason :remote-browser-file-not-private})
                                 :missing (refused {:reason :remote-browser-file-unreadable})
                                 :not-a-path (refused {:reason :remote-browser-file-unreadable})
                                 :cut-inside-a-character (refused {:reason :remote-browser-file-unreadable})
                                 :impossible-path (refused {:reason :remote-browser-file-unreadable})
                                 :plain-socket (refused {:reason :invalid-remote-browser})}
                      :dials 0}
                     {:refusals refusals :dials dials})))
