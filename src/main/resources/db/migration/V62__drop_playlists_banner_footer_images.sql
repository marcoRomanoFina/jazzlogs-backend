-- A playlist's page now shows only its cover and principal images: the banner
-- and footer slots V42 added are gone. Only the URLs go with them; the files
-- already uploaded stay in storage.
ALTER TABLE playlists DROP COLUMN banner_image_url;
ALTER TABLE playlists DROP COLUMN footer_image_url;
