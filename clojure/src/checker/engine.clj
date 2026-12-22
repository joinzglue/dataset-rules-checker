(ns checker.engine
  "Применение скомпилированных правил к данным и расчёт исходной статистики.")

(defn- eval-record-rules [rules records]
  (vec
   (for [rec  records
         rule rules
         :let [ctx {"text"  (get rec "text" "")
                    "label" (get rec "label" "")}]
         :when ((:pred rule) ctx)]
     {"code"     (:code rule)
      "severity" (:severity rule)
      "scope"    "record"
      "row_ids"  [(get rec "id")]
      "message"  ((:render rule) ctx)})))

(defn- eval-group-rules [rules groups scope]
  (vec
   (for [grp  groups
         rule rules
         :let [ctx {"count"           (get grp "count")
                    "distinct_labels" (get grp "distinct_labels")
                    "distinct_texts"  (get grp "distinct_texts")}]
         :when ((:pred rule) ctx)]
     {"code"     (:code rule)
      "severity" (:severity rule)
      "scope"    scope
      "row_ids"  (vec (get grp "row_ids"))
      "message"  ((:render rule) ctx)})))

(defn compute-stats
  "Считает исходную статистику: число записей, распределение меток и замечаний по кодам."
  [records issues]
  {"total"        (count records)
   "label_counts" (frequencies (map #(get % "label" "") records))
   "issue_counts" (frequencies (map #(get % "code") issues))})

(defn evaluate
  "Применяет скомпилированный набор правил к данным запроса и возвращает ответ."
  [compiled-ruleset request]
  (let [records      (or (get request "records") [])
        exact-groups (or (get request "exact_groups") [])
        by-scope     (group-by :scope (:rules compiled-ruleset))
        issues       (into []
                           (concat
                            (eval-record-rules (get by-scope "record") records)
                            (eval-group-rules (get by-scope "exact-group") exact-groups "exact-group")))]
    {"classes" (:classes compiled-ruleset)
     "issues"  issues
     "stats"   (compute-stats records issues)}))
