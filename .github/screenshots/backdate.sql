-- Cotes antidatées pour les captures : une courbe réaliste de 7 jours à 1 an sur les cartes de la collection.
WITH d(n, f) AS (VALUES (365,0.58),(300,0.63),(240,0.70),(180,0.66),(120,0.75),(90,0.79),(75,0.84),(60,0.81),(45,0.86),(30,0.88),(25,0.91),(20,0.87),(15,0.92),(10,0.95),(7,0.93),(6,0.95),(5,0.94),(4,0.97),(3,0.96),(2,0.98),(1,0.97))
INSERT INTO price_quotes (item_kind, catalog_id, language, finish, graded_key, source, price_cents, currency, sales_30d, recorded_at)
SELECT q.item_kind, q.catalog_id, q.language, q.finish, q.graded_key, q.source, CAST(q.price_cents * d.f AS INTEGER),
       q.currency, q.sales_30d, strftime('%Y-%m-%dT%H:%M:%S+00:00', q.recorded_at, '-' || d.n || ' days')
FROM price_quotes q, d
WHERE q.catalog_id IN (SELECT catalog_id FROM collection_entries) AND q.graded_key IS NULL
  -- Moyenne d'amorce : la recopier dans le passé donnerait une courbe en dents de scie.
  AND q.source <> 'cardmarket_avg';
