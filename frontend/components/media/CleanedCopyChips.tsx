import Link from "next/link";
import { Sparkles } from "lucide-react";

import { CLEANED_COPY_LABEL, ORIGINAL_LABEL, cleanedCopyIdOf, isCleanedCopy } from "@/lib/cleanPhoto";
import { RECORD_VIEW_HREF } from "@/lib/recordView";
import type { MediaFile } from "@/lib/types";

const CHIP_CLASS =
  "inline-flex items-center gap-1 rounded-full border border-purple-200 bg-purple-50 px-2 py-0.5 text-[11px] font-semibold text-purple-800 dark:border-purple-800 dark:bg-purple-950 dark:text-purple-200";

const LINK_CLASS =
  "inline-flex items-center gap-1 rounded-full px-1 py-0.5 text-xs font-semibold text-purple-700 underline-offset-2 hover:underline pointer-coarse:py-2 dark:text-purple-300";

export function CleanedCopyChips({
  media,
  className = ""
}: {
  media: Pick<MediaFile, "id" | "derivedFromId" | "derivedCopyIds">;
  className?: string;
}) {
  const originalId = isCleanedCopy(media) ? (media.derivedFromId as string) : null;
  const copyId = originalId ? null : cleanedCopyIdOf(media);
  if (!originalId && !copyId) return null;
  return (
    <div className={`flex flex-wrap items-center gap-1.5 ${className}`} data-row-ignore="">
      {originalId ? (
        <>
          <span className={CHIP_CLASS} data-testid="cleaned-copy-label">
            <Sparkles className="h-3 w-3" aria-hidden />
            {CLEANED_COPY_LABEL}
          </span>
          <Link href={RECORD_VIEW_HREF.media(originalId)} className={LINK_CLASS}>
            {ORIGINAL_LABEL}
          </Link>
        </>
      ) : copyId ? (
        <Link href={RECORD_VIEW_HREF.media(copyId)} className={LINK_CLASS} data-testid="cleaned-copy-link">
          <Sparkles className="h-3 w-3" aria-hidden />
          {CLEANED_COPY_LABEL}
        </Link>
      ) : null}
    </div>
  );
}
