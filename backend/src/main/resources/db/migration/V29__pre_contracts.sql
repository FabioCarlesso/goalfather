-- Pré-contrato (issue #141).
-- Compatível com H2 (MODE=PostgreSQL) e Postgres.

-- O acordo do jogador com o próximo clube, na linha dele: some junto quando ele
-- muda de clube, é vendido ou se aposenta. As colunas andam juntas
-- (`pre_contract_club_id` nulo = não assinou); só a cláusula é opcional.
ALTER TABLE players ADD COLUMN pre_contract_club_id BIGINT;
ALTER TABLE players ADD COLUMN pre_contract_club_name VARCHAR(255);
ALTER TABLE players ADD COLUMN pre_contract_salary BIGINT;
ALTER TABLE players ADD COLUMN pre_contract_years INT;
ALTER TABLE players ADD COLUMN pre_contract_release_clause BIGINT;
ALTER TABLE players ADD COLUMN pre_contract_from DATE;

-- O salário oferecível vai até US$ 100 milhões por mês (issue #138), e INT em
-- centavos só comporta US$ 21,4 milhões: a gravação falhava. Num pré-contrato a
-- falha só apareceria meses depois, na chegada do jogador.
ALTER TABLE players ALTER COLUMN salary SET DATA TYPE BIGINT;
