DROP TABLE IF EXISTS conversations, users;

CREATE TABLE users
(
    id       INT PRIMARY KEY,
    username TEXT,
    role     TEXT
);
CREATE TABLE conversations
(
    id      INT PRIMARY KEY,
    name    TEXT,
    user_id INT
);

INSERT INTO users
VALUES (1, 'andrey', 'ADMIN')
     , (2, 'bob', 'USER');

INSERT INTO conversations
VALUES (1, 'general', 1)
     , (2, 'some andrey', 1)
     , (3, 'some bob', 2);