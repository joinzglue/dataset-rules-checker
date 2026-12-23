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

(defn- eval-dataset-rules [rules classes label-counts]
  (if (or (empty? rules) (empty? classes))
    []
    (let [valid-total (reduce + 0 (map #(get label-counts % 0) classes))]
      (if (zero? valid-total)
        []
        (vec
         (for [cls  classes
               rule rules
               :let [cls-count (get label-counts cls 0)
                     cls-share (/ (* 100.0 cls-count) (double valid-total))
                     ctx       {"class"       cls
                                "class_share" cls-share
                                "class_count" cls-count}]
               :when ((:pred rule) ctx)]
           {"code"     (:code rule)
            "severity" (:severity rule)
            "scope"    "dataset"
            "class"    cls
            "row_ids"  []
            "message"  ((:render rule) ctx)}))))))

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
        fuzzy-groups (or (get request "fuzzy_groups") [])
        classes      (:classes compiled-ruleset)
        label-counts (frequencies (map #(get % "label" "") records))
        by-scope     (group-by :scope (:rules compiled-ruleset))
        issues       (into []
                           (concat
                            (eval-record-rules  (get by-scope "record") records)
                            (eval-group-rules   (get by-scope "exact-group") exact-groups "exact-group")
                            (eval-group-rules   (get by-scope "fuzzy-group") fuzzy-groups "fuzzy-group")
                            (eval-dataset-rules (get by-scope "dataset") classes label-counts)))]
    {"classes" classes
     "issues"  issues
     "stats"   {"total"        (count records)
                "label_counts" label-counts
                "issue_counts" (frequencies (map #(get % "code") issues))}}))
