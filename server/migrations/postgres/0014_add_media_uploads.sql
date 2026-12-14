-- Phase 62: 사진 업로드 키 발급 기록. 발급된 키만 업로드(PUT /media/upload/{key})·품목 연결을 허용하고,
-- 한 키는 한 품목만 쓴다(claimed_item_id). 품목에 쓰이지 않은 키·파일은 주기 정리 작업이 지운다.

CREATE TABLE media_uploads (
    key VARCHAR(255) NOT NULL, 
    household_id BIGINT NOT NULL, 
    issued_by BIGINT, 
    issued_at TIMESTAMP WITH TIME ZONE NOT NULL, 
    expires_at TIMESTAMP WITH TIME ZONE NOT NULL, 
    uploaded_at TIMESTAMP WITH TIME ZONE, 
    claimed_item_id BIGINT, 
    PRIMARY KEY (key), 
    FOREIGN KEY(household_id) REFERENCES households (id) ON DELETE CASCADE, 
    FOREIGN KEY(issued_by) REFERENCES users (id) ON DELETE SET NULL, 
    FOREIGN KEY(claimed_item_id) REFERENCES items (id) ON DELETE SET NULL
);

CREATE INDEX ix_media_uploads_claimed_item ON media_uploads (claimed_item_id);

CREATE INDEX ix_media_uploads_expires_at ON media_uploads (expires_at);

-- 백필: 기존 품목이 쓰는 사진 키를 이미 올라가 품목에 연결된 키로 기록한다(발급·업로드 시각 = 품목 등록 시각).
-- 같은 키를 여러 품목이 쓰고 있으면(이전 버전 결함) id 가 가장 작은 품목에 연결한다.
INSERT INTO media_uploads (key, household_id, issued_by, issued_at, expires_at, uploaded_at, claimed_item_id) 
SELECT u.image_key, i.household_id, i.created_by, i.created_at, i.created_at, i.created_at, i.id 
FROM (
    SELECT s.image_key, MIN(s.item_id) AS item_id FROM (
        SELECT detail_image_key AS image_key, id AS item_id FROM items 
        WHERE detail_image_key IS NOT NULL AND detail_image_key <> '' 
        UNION ALL 
        SELECT thumb_image_key AS image_key, id AS item_id FROM items 
        WHERE thumb_image_key IS NOT NULL AND thumb_image_key <> ''
    ) AS s GROUP BY s.image_key
) AS u 
JOIN items i ON i.id = u.item_id;
