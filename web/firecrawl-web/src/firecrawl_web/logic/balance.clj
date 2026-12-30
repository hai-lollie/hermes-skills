(ns firecrawl-web.logic.balance)

(def request
  "What to ask the provider for the credits that remain."
  {:method :get :path "/team/credit-usage"})

(defn balance
  "The credits that remain, those of the plan and the end of the billing period."
  [answer]
  (let [{:keys [remainingCredits planCredits billingPeriodEnd]} (:data answer)]
    (when-not (number? remainingCredits)
      (throw (ex-info "The provider did not say how many credits remain" {:reason :unexpected-answer})))
    {:remaining remainingCredits :plan planCredits :period-ends billingPeriodEnd}))
