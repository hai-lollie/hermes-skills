(ns proton-pass.managed-browser-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [matcher-combinators.test :refer [match?]]
            [proton-pass.logic.managed-browser :as managed-browser])
  (:import [java.nio ByteOrder]))

(def ^:private published
  {:endpoint "http://127.0.0.1:34444" :port 34444 :browser-path "/devtools/browser/synthetic-1"})

(deftest a-port-file-names-one-browser-test
  (testing "a complete port file gives the loopback endpoint and that browser's own path"
    (is (match? {:unix published :windows published :trailing-newline published}
                {:unix (managed-browser/published-browser "34444\n/devtools/browser/synthetic-1")
                 :windows (managed-browser/published-browser "34444\r\n/devtools/browser/synthetic-1")
                 :trailing-newline (managed-browser/published-browser "34444\n/devtools/browser/synthetic-1\n")})))
  (testing "a file that is empty, half written or malformed names no browser"
    (doseq [port-file-text [nil "" "\n" "34444" "34444\n" "34444\n/devtools/browser/" "\n/devtools/browser/synthetic-1"
                            "34444@host.invalid\n/devtools/browser/synthetic-1"
                            "34444\n/devtools/page/synthetic-1"
                            "34444\n/devtools/browser/synthetic-1\nextra"]]
      (is (nil? (managed-browser/published-browser port-file-text)) (pr-str port-file-text)))))

(deftest only-the-browser-that-wrote-the-port-file-matches-test
  (testing "the browser on the port must report the exact path its port file holds"
    (is (true? (managed-browser/same-browser?
                published {:webSocketDebuggerUrl "ws://127.0.0.1:34444/devtools/browser/synthetic-1"}))))
  (testing "another browser, another program or no answer is not that browser"
    (doseq [version [nil {} [] "text" 7
                     {:webSocketDebuggerUrl nil}
                     {:webSocketDebuggerUrl 7}
                     {:webSocketDebuggerUrl "not a url"}
                     {:webSocketDebuggerUrl "ws://127.0.0.1:34444/devtools/browser/synthetic-12"}
                     {:webSocketDebuggerUrl "ws://127.0.0.1:34444/devtools/browser/synthetic-2"}
                     {:webSocketDebuggerUrl "ws://127.0.0.1:34445/devtools/browser/synthetic-1"}
                     {:webSocketDebuggerUrl "ws://host.invalid:34444/devtools/browser/synthetic-1"}]]
      (is (false? (managed-browser/same-browser? published version)) (pr-str version)))))

(deftest a-page-belongs-to-the-browser-on-its-own-port-test
  (testing "a page is the browser's own when its DevTools socket is on the browser's address and port"
    (is (true? (managed-browser/own-page?
                published {:webSocketDebuggerUrl "ws://127.0.0.1:34444/devtools/page/synthetic-page"}))))
  (testing "a socket anywhere else, or none, is not the browser's page"
    (doseq [socket-address [nil "" "not a url" 7
                            "ws://127.0.0.1:34445/devtools/page/synthetic-page"
                            "ws://127.0.0.1:344440/devtools/page/synthetic-page"
                            "ws://127.0.0.1:34444@host.invalid/devtools/page/synthetic-page"
                            "ws://host.invalid:34444/devtools/page/synthetic-page"
                            "wss://127.0.0.1:34444/devtools/page/synthetic-page"
                            "ws://127.0.0.1:34444/devtools/browser/synthetic-1"]]
      (is (false? (managed-browser/own-page? published {:webSocketDebuggerUrl socket-address})) (pr-str socket-address)))))

(def ^:private socket-tables
  (str "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode\n"
       "   0: 0100007F:868C 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 11 1\n"
       "   1: 0100007F:868D 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1001        0 12 1\n"
       "   2: 0100007F:868E 0100007F:868C 01 00000000:00000000 00:00000000 00000000  1002        0 13 1\n"
       "  13: 00000000:868F 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1003        0 14 1\n"
       "   0: 0000000000000000FFFF00000100007F:8690 00000000000000000000000000000000:0000 0A"
       " 00000000:00000000 00:00000000 00000000  1004        0 15 1\n"))

(deftest socket-tables-name-the-user-behind-a-loopback-port-test
  (testing "only a socket listening on 127.0.0.1 itself, IPv4-mapped included, names its user"
    (is (= {:own #{1000} :another-user #{1001} :connection-only #{} :every-address #{} :mapped #{1004} :unused #{}}
           (update-vals {:own 34444 :another-user 34445 :connection-only 34446 :every-address 34447
                         :mapped 34448 :unused 34449}
                        #(managed-browser/loopback-listener-ids socket-tables ByteOrder/LITTLE_ENDIAN %)))))
  (testing "the kernel writes addresses in the host's byte order, and the other order is another address"
    (let [big-endian-tables (-> socket-tables
                                (str/replace "0000000000000000FFFF00000100007F" "00000000000000000000FFFF7F000001")
                                (str/replace "0100007F" "7F000001"))
          own-and-mapped (fn [tables byte-order]
                           (mapv #(managed-browser/loopback-listener-ids tables byte-order %) [34444 34448]))]
      (is (= {:big-endian-host [#{1000} #{1004}] :big-endian-table-elsewhere [#{} #{}] :little-endian-table-elsewhere [#{} #{}]}
             {:big-endian-host (own-and-mapped big-endian-tables ByteOrder/BIG_ENDIAN)
              :big-endian-table-elsewhere (own-and-mapped big-endian-tables ByteOrder/LITTLE_ENDIAN)
              :little-endian-table-elsewhere (own-and-mapped socket-tables ByteOrder/BIG_ENDIAN)})))))
