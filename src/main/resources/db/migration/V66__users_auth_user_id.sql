-- Authentication moves from Supabase Auth to Clerk (#157). The user's id at
-- the auth provider is no longer a uuid (Clerk's look like "user_2abc..."), so
-- the column becomes text, under a name that says what it is rather than who
-- issues it. Existing rows keep their old ids, now as text; they simply never
-- match a Clerk token.
ALTER TABLE users RENAME COLUMN supabase_user_id TO auth_user_id;
ALTER TABLE users ALTER COLUMN auth_user_id TYPE varchar(255) USING auth_user_id::text;
ALTER TABLE users RENAME CONSTRAINT uktamcja6eov3opw7ij5pm3o3v7 TO uq_users_auth_user_id;
