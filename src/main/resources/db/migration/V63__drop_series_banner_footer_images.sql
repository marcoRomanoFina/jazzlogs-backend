-- A series' page now shows only its cover and principal images: the banner
-- and footer slots V40 added are gone. Chapter images are untouched.
ALTER TABLE series DROP COLUMN banner_image_url;
ALTER TABLE series DROP COLUMN footer_image_url;
