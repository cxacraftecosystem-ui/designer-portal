ALTER TABLE "MediaFile" ADD COLUMN IF NOT EXISTS "derivedFromId" TEXT;
ALTER TABLE "MediaFile" ADD COLUMN IF NOT EXISTS "derivation" JSONB;
CREATE INDEX IF NOT EXISTS "MediaFile_derivedFromId_idx" ON "MediaFile"("derivedFromId");
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'MediaFile_derivedFromId_fkey') THEN
        ALTER TABLE "MediaFile" ADD CONSTRAINT "MediaFile_derivedFromId_fkey" FOREIGN KEY ("derivedFromId") REFERENCES "MediaFile"("id") ON DELETE NO ACTION ON UPDATE NO ACTION;
    END IF;
END $$;
