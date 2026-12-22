-- Propostas a clubes da IA (issue #140). Compatível com H2 (MODE=PostgreSQL) e Postgres.
--
-- O clube da IA pode contrapropor: a proposta passa ao status COUNTERED, que,
-- como PENDING, ainda tem saída (o comprador aceita ou retira). O valor pedido
-- fica em `counter_amount`, preenchido só nesse status, como o `expiry_reason`
-- em EXPIRED. Proposta antiga não muda: nenhuma está em COUNTERED.
ALTER TABLE transfer_offers ADD COLUMN counter_amount BIGINT;
