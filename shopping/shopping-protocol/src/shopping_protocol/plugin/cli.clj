(ns shopping-protocol.plugin.cli
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [proton-pass.plugin.cli :as proton-pass]
            [shopping-protocol.logic.address :as address]
            [shopping-protocol.logic.approval :as approval]
            [shopping-protocol.logic.card-code :as card-code]
            [shopping-protocol.logic.choice :as choice]
            [shopping-protocol.logic.config :as config]
            [shopping-protocol.logic.ledger :as ledger]
            [shopping-protocol.logic.price :as price]
            [shopping-protocol.logic.seller :as seller]
            [shopping-protocol.logic.settlement :as settlement]
            [shopping-protocol.logic.site :as site]
            [shopping-protocol.plugin.certificate :as certificate]
            [shopping-protocol.plugin.ledger-store :as ledger-store])
  (:import [java.time OffsetDateTime ZoneId]))

(defn- now!
  "The current time with the configured zone's offset, as ISO text."
  [zone]
  (str (OffsetDateTime/now (ZoneId/of zone))))

(defn- pass-cli-installed?!
  "True when a pass-cli executable is on PATH."
  []
  (boolean (some #(.canExecute (io/file % "pass-cli"))
                 (str/split (or (System/getenv "PATH") "") #":"))))

(defn- proton-pass-card-code!
  "Run Proton Pass's fill-card-code with its own config, keeping its printout out of ours."
  [proton-pass-config request]
  (let [outcome (atom nil)]
    (with-out-str
      (reset! outcome (proton-pass/main! (assoc request :command :fill-card-code :config proton-pass-config))))
    @outcome))

(defn- production-effects
  "The real clock, certificate check, pass-cli lookup and Proton Pass fill."
  [settings]
  {:certificate-check! certificate/certificate-check!
   :pass-cli-installed?! pass-cli-installed?!
   :now! now!
   :fill-card-code! #(proton-pass-card-code! (:proton-pass-config settings) %)})

(defn- check-config
  "Report what is left to set in the merged config."
  [settings _ _]
  (let [problems (config/problems settings)]
    {:ready? (empty? problems) :problems problems}))

(defn- check-site
  "Allow a buying page only on an allowlisted HTTPS site whose certificate is valid."
  [settings {:keys [url]} {:keys [certificate-check!]}]
  (let [verdict (site/purchase-verdict (:site-allowlist settings) url)]
    (if-not (:allowed? verdict)
      verdict
      (let [checked (certificate-check! {:host (:host verdict)})]
        (cond-> (assoc verdict :certificate checked)
          (not= :valid (:certificate checked)) (assoc :allowed? false :reason :bad-certificate))))))

(defn- rank-sellers
  "Rank the sellers found for an item with the configured reputation thresholds."
  [settings {:keys [sellers]} _]
  {:sellers (seller/ranking sellers (:seller settings))})

(defn- price-total
  "Total an offer per payment method and compare it with the user's maximum."
  [_ {:keys [offer max-total max-currency]} _]
  (price/budget-verdict (price/order-totals offer) {:max-total max-total :max-currency max-currency}))

(defn- choose-card
  "Pick the card to pay with from config, showing only its public fields."
  [settings {:keys [card-ending]} _]
  (let [{:keys [card] :as choice} (choice/card-choice (:credit-cards settings) card-ending)]
    (cond-> choice
      card (assoc :card (select-keys card [:ending :max-spend-month :max-spend-currency :bank-mcp])))))

(defn- choose-address
  "Pick the delivery address from config, naming it by label only."
  [settings {:keys [label]} _]
  (let [{:keys [address] :as choice} (choice/address-choice (:delivery-addresses settings) label)]
    (cond-> (dissoc choice :address)
      address (assoc :address-label (:label address)))))

(defn- check-address
  "Compare the address a checkout shows with the chosen configured one, field by field."
  [settings {:keys [label shown]} _]
  (let [{:keys [status address] :as choice} (choice/address-choice (:delivery-addresses settings) label)]
    (if (= :chosen status)
      (assoc (address/address-check address shown (:address-words settings)) :address-label (:label address))
      (dissoc choice :address))))

(defn- sign-in-route!
  "Choose the first available password system in the configured order."
  [settings {:keys [unavailable]} {:keys [pass-cli-installed?!]}]
  (let [available (cond-> #{:hermes-vault}
                    (pass-cli-installed?!) (conj :proton-pass))]
    (choice/sign-in-route (:password-systems settings) (apply disj available unavailable))))

(defn- certified-click
  "Keep an allowed final click only when the review page's certificate is valid."
  [settings page-url effects verdict]
  (let [checked (check-site settings {:url page-url} effects)]
    (if (:allowed? checked)
      verdict
      {:click? false :reason :bad-certificate :certificate (get-in checked [:certificate :certificate])})))

(defn- approval-check!
  "Decide whether the final order click may happen now, on this review page."
  [settings {:keys [approval approved-order current-order page-url]} {:keys [now!] :as effects}]
  (let [verdict-at (fn [now]
                     (let [status (approval/approval-status
                                   (assoc approval :waiting-minutes (:waiting-time-user-reply settings)) now)]
                       (assoc (approval/final-click-verdict status approved-order current-order) :approval status)))
        page-problem (site/approved-page-problem (:site-allowlist settings) page-url (:site approved-order))
        first-look (verdict-at (now! (:timezone settings)))]
    (cond
      page-problem {:click? false :reason page-problem :approval (:approval first-look)}
      (not (:click? first-look)) first-look
      :else (let [certified (certified-click settings page-url effects first-look)]
              (if (:click? certified)
                (verdict-at (now! (:timezone settings)))
                (assoc certified :approval (:approval first-look)))))))

(defn- monthly-spend!
  "Check a purchase against the card's monthly cap using the ledger."
  [settings {:keys [card-ending amount currency]} {:keys [now!]}]
  (let [{:keys [status card] :as choice} (choice/card-choice (:credit-cards settings) card-ending)]
    (if (= :chosen status)
      (ledger/monthly-cap-verdict card (ledger-store/entries! (:ledger-file settings))
                                  {:amount amount :currency currency}
                                  (now! (:timezone settings)) (:timezone settings) (:reservation-hours settings))
      choice)))

(defn- allowlisted-site?
  "True when a ledger request's site falls under a :site-allowlist entry."
  [settings site]
  (boolean (and (string? site) (site/allowlist-entry (:site-allowlist settings) site))))

(def ^:private off-allowlist {:error :not-on-allowlist :field :site})

(defn- reserve-budget!
  "Reserve an order's amount on the card's cap under the ledger lock, timed once it is held."
  [settings {:keys [card-ending site] :as options} {:keys [now!]}]
  (let [{:keys [status card] :as choice} (choice/card-choice (:credit-cards settings) card-ending)
        zone (:timezone settings)]
    (cond
      (not (allowlisted-site? settings site)) off-allowlist
      (not= :chosen status) choice
      :else (ledger-store/change! (:ledger-file settings)
                                  #(ledger/reserve card % (assoc options :at (now! zone)) zone
                                                   (:reservation-hours settings))))))

(defn- release-budget!
  "Release an unused budget reservation under the ledger lock."
  [settings {:keys [purchase-id]} _]
  (ledger-store/change! (:ledger-file settings) #(ledger/release % purchase-id)))

(defn- record-purchase!
  "Record a placed order once per purchase id, at the time the ledger lock is held."
  [settings {:keys [site] :as options} {:keys [now!]}]
  (cond
    (contains? options :at) {:error :unsupported-option :option :at}
    (not (allowlisted-site? settings site)) off-allowlist
    :else (ledger-store/change! (:ledger-file settings)
                                #(ledger/record-purchase % (assoc options :at (now! (:timezone settings)))))))

(defn- settlement-check
  "Read the bank's charges for a placed order."
  [_ {:keys [order charges]} _]
  (settlement/settlement-verdict order charges))

(defn- fill-card-code!
  "Fill the card's security code through Proton Pass, only once the final click is allowed."
  [settings options {:keys [fill-card-code!] :as effects}]
  (let [click-verdict (approval-check! settings options effects)
        {:keys [status request] :as outcome} (card-code/fill-request settings options click-verdict)]
    (if (= :ready status)
      (fill-card-code! request)
      outcome)))

(def ^:private commands
  {:check-config check-config
   :check-site check-site
   :rank-sellers rank-sellers
   :price-total price-total
   :choose-card choose-card
   :choose-address choose-address
   :check-address check-address
   :sign-in-route sign-in-route!
   :approval-check approval-check!
   :monthly-spend monthly-spend!
   :reserve-budget reserve-budget!
   :release-budget release-budget!
   :record-purchase record-purchase!
   :settlement-check settlement-check
   :fill-card-code fill-card-code!})

(defn- internal-error
  "An unexpected failure as one map that names only its type, never its message."
  [failure]
  {:error :internal-error :type (.getSimpleName (class failure))})

(defn run-command!
  "Run one command once the config is ready, turning refusals and failures into reasons."
  [settings {:keys [command] :as options} effects]
  (if-let [command-fn (commands command)]
    (try
      (let [{:keys [ready? problems]} (check-config settings options effects)]
        (if (or ready? (= :check-config command))
          (command-fn settings options effects)
          {:error :config-not-ready :problems problems}))
      (catch clojure.lang.ExceptionInfo refusal
        (let [{:keys [reason field]} (ex-data refusal)]
          (cond-> {:error (or reason :refused)}
            field (assoc :field field))))
      (catch Exception failure (internal-error failure))
      (catch StackOverflowError failure (internal-error failure)))
    {:error :unknown-command :known (vec (sort (keys commands)))}))

(defn- invalid-config
  "A config file that cannot be read, naming only the failure's type, never the file's text."
  [failure]
  {:error :invalid-config :type (.getSimpleName (class failure))})

(defn- settings-or-refusal!
  "Load the merged config, keeping shipped abbreviations, or a refusal naming the failure."
  [config-path]
  (try {:settings (config/with-shipped-address-words (proton-pass/load-settings! config-path)
                    (:address-words (edn/read-string (slurp config-path))))}
       (catch Exception failure {:refusal (invalid-config failure)})
       (catch StackOverflowError failure {:refusal (invalid-config failure)})))

(defn answer!
  "Run a command with a config path and effects laid over production; print the result."
  [config-path options effects]
  (let [{:keys [settings refusal]} (settings-or-refusal! config-path)
        outcome (or refusal (run-command! settings options (merge (production-effects settings) effects)))]
    (prn outcome)
    outcome))

(defn main!
  "Command line: run the command with ./config.edn, its local file and production effects."
  [options]
  (if-let [option (first (filter #(contains? options %) [:effects :config]))]
    (doto {:error :unsupported-option :option option} prn)
    (answer! "config.edn" options {})))
