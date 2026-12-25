CREATE TABLE publisher_lease (
    publisher_id INT PRIMARY KEY,
    owner_id VARCHAR(40) NOT NULL,
    expires_ms BIGINT NOT NULL
);
INSERT INTO publisher_lease VALUES(1,'',0);
