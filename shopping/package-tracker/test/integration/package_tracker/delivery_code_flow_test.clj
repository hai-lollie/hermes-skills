(ns package-tracker.delivery-code-flow-test
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [package-tracker.logic.mail :as mail]
            [package-tracker.plugin.cli :as cli]
            [package-tracker.plugin.tracking-store :as store]
            [package-tracker.workspace :as workspace]
            [state-flow.api :as flow :refer [defflow]]
            [state-flow.assertions.matcher-combinators :refer [match?]]))

(def ^:private lamp-id "order:amazon.com.br:701-0000000-0000001")

(def ^:private tea-id "order:mercado livre:2000000000000001/2000000000000002")

(def ^:private lamp-mail
  {:provider :shop :message-id "lamp" :sent-at "2027-01-05T11:08:00Z" :from {:name "Amazon.com.br"}
   :subject "Em rota de entrega: “Example Lamp”"
   :html (str "<p>Seu pacote está em rota de entrega!</p><p>Pedido nº 701-0000000-0000001</p>"
              "<a href=\"https://shop.example/track\">Rastrear pacote</a>"
              "<p>Sua senha de recebimento é <b>012345</b></p>")})

(def ^:private tea-mail
  {:provider :shop :message-id "tea" :sent-at "2027-01-02T12:00:01Z" :from {:name "Mercado Livre"}
   :subject "Sua compra tem uma palavra-chave"
   :html (str "<p>Example Tea</p><p>Palavra-chave: <b>JARDIM</b></p><a href=\"https://market.example/my_purchases/"
              "2000000000000001/status?packId=2000000000000002\">Rastrear envio</a>")})

(def ^:private tea-order
  {:merchant "Mercado Livre" :order "2000000000000001" :parcel "2000000000000002" :product "Green tea"
   :status :order-confirmed :page "https://market.example/my_purchases/2000000000000001"})

(defn- tracker!
  "A workspace whose one shop without shipping mail is Mercado Livre."
  []
  (let [directory (workspace/workspace! "package-tracker-codes")
        project (System/getProperty "user.dir")
        paths {:workspace directory
               :config (str directory "/config.edn")
               :messages-dir (str directory "/messages")
               :state-file (str directory "/tracking.edn")
               :lookup-log (str directory "/lookups.json")}]
    (spit (:config paths) (pr-str {:schedule {:timezone "America/Sao_Paulo" :times ["10:00"]}
                                   :alerts {:lead-minutes 2 :quiet-hours {:from "22:00" :to "07:30"}}
                                   :locale-files [(str project "/src/package_tracker/en_us.edn")
                                                  (str project "/src/package_tracker/pt_br.edn")]
                                   :messages-dir (:messages-dir paths)
                                   :state-file (:state-file paths)
                                   :tempfile (str directory "/tracking.edn.tmp")
                                   :lookup-log (:lookup-log paths)
                                   :no-mail-merchants ["Mercado Livre"]
                                   :mail {:providers [] :lookback-days 45}}))
    paths))

(defn- cleanup!
  "Delete the flow's workspace."
  [{:keys [workspace]}]
  (workspace/delete-workspace! workspace))

(defn- printed!
  "What one command prints at a moment, or the EDN of its refusal."
  [{:keys [config]} command at options]
  (try (with-out-str (cli/main! (merge {:command command :config config :at at} options)))
       (catch clojure.lang.ExceptionInfo refused
         (pr-str {:refused (:reason (ex-data refused)) :fields (mapv first (:problems (ex-data refused)))}))))

(defn- answer!
  "The value one command prints at a moment, or why it was refused."
  [paths command at options]
  (edn/read-string (printed! paths command at options)))

(defn- scan!
  "Scan mails as a sweep does, and answer everything it printed."
  [paths at & messages]
  (store/write-messages! (:messages-dir paths) (map mail/tracker-message messages))
  (printed! paths :scan at {}))

(defn- saved-text
  "Both saved files as one text."
  [{:keys [state-file lookup-log]}]
  (str/join (map #(if (.exists (io/file %)) (slurp %) "") [state-file lookup-log])))

(defflow a-code-mailed-on-the-delivery-day-replaces-the-alert-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "one message tells the code and the delivery, once"
             [paths (flow/get-state identity)
              scanned (flow/invoke #(scan! paths "2027-01-05T13:00:00Z" lamp-mail))
              codes (flow/invoke #(answer! paths :codes "2027-01-05T13:00:00Z" {}))
              alerts (flow/invoke #(answer! paths :alerts "2027-01-05T13:00:00Z" {}))
              told (flow/invoke #(answer! paths :ack-code "2027-01-05T13:01:00Z"
                                          (select-keys (first codes) [:shipment-id :code-id])))
              _ (flow/invoke #(scan! paths "2027-01-05T18:00:00Z" lamp-mail))
              later (flow/invoke #(mapv (fn [command] (answer! paths command "2027-01-05T18:00:00Z" {}))
                                        [:codes :alerts :pending]))]
             (match? false (str/includes? scanned "012345"))
             (match? [{:shipment-id lamp-id :occasion :delivery-day :what #"^Delivery code 012345\."}] codes)
             (match? [] alerts)
             (match? {:acknowledged lamp-id :codes 0} told)
             (match? [[] [] []] later)))

(defflow a-code-known-at-the-purchase-is-sent-twice-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "the word is told when found in the mail and again when the page shows the delivery day"
             [paths (flow/get-state identity)
              :let [lookup {:shipment-id tea-id :result :found}
                    ack! (fn [at code] (answer! paths :ack-code at (select-keys code [:shipment-id :code-id])))]
              _ (flow/invoke #(answer! paths :add-order "2027-01-02T12:30:00Z" tea-order))
              _ (flow/invoke #(scan! paths "2027-01-02T13:00:00Z" tea-mail))
              found (flow/invoke #(answer! paths :codes "2027-01-02T13:00:00Z" {}))
              _ (flow/invoke #(ack! "2027-01-02T13:01:00Z" (first found)))
              arriving (flow/invoke #(answer! paths :record-lookup "2027-01-04T13:00:00Z"
                                              (assoc lookup :status :out-for-delivery :delivery-code "jardim")))
              on-the-day (flow/invoke #(answer! paths :codes "2027-01-04T13:00:00Z" {}))
              alerts (flow/invoke #(answer! paths :alerts "2027-01-04T13:00:00Z" {}))
              _ (flow/invoke #(ack! "2027-01-04T13:01:00Z" (first on-the-day)))
              same (flow/invoke #(answer! paths :record-lookup "2027-01-04T18:00:00Z"
                                          (assoc lookup :status :out-for-delivery :delivery-code "jardim")))
              before (flow/invoke #(saved-text paths))
              delivered (flow/invoke #(answer! paths :record-lookup "2027-01-04T19:00:00Z"
                                               (assoc lookup :status :delivered :delivery-code "jardim")))
              after (flow/invoke #(saved-text paths))]
             (match? [{:shipment-id tea-id :occasion :found :what #"^Delivery code JARDIM\..*Green tea"}] found)
             (match? {:next :codes} arriving)
             (match? [{:shipment-id tea-id :occasion :delivery-day}] on-the-day)
             (match? [] alerts)
             (match? true (= {:shipment-id tea-id :result :found :status :out-for-delivery} same))
             (match? true (str/includes? before "JARDIM"))
             (match? {:send {:what #"Delivered"}} delivered)
             (match? false (str/includes? (str/upper-case after) "JARDIM"))))

(defflow a-code-on-a-page-does-not-hide-other-news-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "a page that shows a new status and a code answers with both"
             [paths (flow/get-state identity)
              _ (flow/invoke #(answer! paths :add-order "2027-01-02T12:30:00Z" tea-order))
              shipped (flow/invoke #(answer! paths :record-lookup "2027-01-03T13:00:00Z"
                                             {:shipment-id tea-id :result :found :status :in-transit
                                              :delivery-code "jardim"}))
              log (flow/invoke #(slurp (:lookup-log paths)))]
             (match? {:next :codes :send {:what #"In transit"}} shipped)
             (match? false (str/includes? (str/upper-case log) "JARDIM"))))

(defflow a-code-found-at-night-is-marked-quiet-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "each code says whether its notification must stay silent, by the user's own clock"
             [paths (flow/get-state identity)
              _ (flow/invoke #(answer! paths :add-order "2027-01-02T12:30:00Z" tea-order))
              _ (flow/invoke #(scan! paths "2027-01-03T06:00:00Z" tea-mail))
              quiet (flow/invoke #(mapv (fn [at] (:quiet? (first (answer! paths :codes at {}))))
                                        ["2027-01-03T06:00:00Z" "2027-01-03T10:29:00Z" "2027-01-03T10:30:00Z"
                                         "2027-01-04T00:59:00Z" "2027-01-04T01:00:00Z"]))]
             (match? [true true false false true] quiet)))

(defflow a-code-beside-a-carrier-is-printed-only-by-its-own-command-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "flattened HTML never carries the code into the carrier, the reminder or another command"
             [paths (flow/get-state identity)
              :let [at "2027-01-05T13:00:00Z"
                    mail (assoc lamp-mail :html (str "<p>Pedido nº 701-0000000-0000001</p>"
                                                     "<p>Seu pacote está em rota de entrega.</p>"
                                                     "<p>Transportadora: Example Express</p>"
                                                     "<p>Sua senha de recebimento é <b>012345</b></p>"))]
              scanned (flow/invoke #(scan! paths at mail))
              others (flow/invoke #(str/join (map (fn [command] (printed! paths command at {}))
                                                  [:pending :alerts :open-shipments])))
              codes (flow/invoke #(printed! paths :codes at {}))]
             (match? [false false true] (mapv #(str/includes? % "012345") [scanned others codes]))
             (match? true (str/includes? others "Example Express"))))

(defflow an-unusable-code-changes-nothing-flow
  {:init tracker! :cleanup cleanup!}
  (flow/flow "every refusal names its field and leaves both files alone"
             [paths (flow/get-state identity)
              :let [at "2027-01-03T13:00:00Z"
                    found {:shipment-id tea-id :result :found :status :in-transit}
                    failed {:shipment-id tea-id :result :failed :reason :blocked}
                    unusable ["" "ab" "two words" "a.b.c" (apply str (repeat 21 "a")) 123456 :jardim false]
                    attempts (concat (for [reading (concat (map #(assoc found :delivery-code %) unusable)
                                                           (map #(assoc failed :delivery-code %) ["jardim" false]))]
                                       [:record-lookup reading :unusable-reading [:delivery-code]])
                                     [[:ack-code {:shipment-id tea-id :code-id "00000000"}
                                       :nothing-pending [:shipment-id]]])]
              _ (flow/invoke #(answer! paths :add-order "2027-01-02T12:30:00Z" tea-order))
              before (flow/invoke #(saved-text paths))
              refusals (flow/invoke #(mapv (fn [[command options]] (answer! paths command at options)) attempts))
              after (flow/invoke #(saved-text paths))
              accepted (flow/invoke #(mapv (fn [code]
                                             (:next (answer! paths :record-lookup at (assoc found :delivery-code code))))
                                           ["abc" (apply str (repeat 20 "a")) "012345" "maçã"]))]
             (match? (mapv (fn [[_ _ reason fields]] {:refused reason :fields fields}) attempts) refusals)
             (match? true (= before after))
             (match? [:codes :codes :codes :codes] accepted)))
