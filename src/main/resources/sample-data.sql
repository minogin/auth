-- Sample dataset for the Google-Docs example, shared by the demo and the integration test.
--   user 1  -> owner of document 10
--   user 2  -> plain member of org 100
--   user 3  -> admin of org 100
--   user 4  -> unrelated, but owns folder 500
--   document 10 -> owned by user 1, belongs to org 100, lives in folder 500

DROP TABLE IF EXISTS documents, folders, org_members, organizations, users;

CREATE TABLE users (id INT PRIMARY KEY);
CREATE TABLE organizations (id INT PRIMARY KEY);
CREATE TABLE org_members (org_id INT, user_id INT, role TEXT);
CREATE TABLE folders (id INT PRIMARY KEY, owner_id INT);
CREATE TABLE documents (id INT PRIMARY KEY, owner_id INT, org_id INT, folder_id INT);

INSERT INTO users VALUES (1), (2), (3), (4);
INSERT INTO organizations VALUES (100);
INSERT INTO org_members VALUES (100, 2, 'member'), (100, 3, 'admin');
INSERT INTO folders VALUES (500, 4);
INSERT INTO documents VALUES (10, 1, 100, 500);
