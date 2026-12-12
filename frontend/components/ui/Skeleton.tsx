import { cn } from "@/lib/utils";

export function Skeleton({ className }: { className?: string }) {
  return <span aria-hidden className={cn("block rounded-sm bg-line-200/60 motion-safe:animate-pulse", className)} />;
}
