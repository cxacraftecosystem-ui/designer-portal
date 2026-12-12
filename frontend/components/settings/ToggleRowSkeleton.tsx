import { Skeleton } from "@/components/ui/Skeleton";

export function ToggleRowSkeleton({ label, description, className = "" }: { label: string; description?: string; className?: string }) {
  return (
    <div aria-hidden className={`flex min-h-11 items-center justify-between gap-4 rounded-md py-2 ${className}`}>
      <div className="min-w-0">
        <span className="block text-sm font-medium text-ink-900">{label}</span>
        {description ? <div className="mt-0.5 text-xs leading-5 text-ink-500">{description}</div> : null}
      </div>
      <Skeleton className="h-7 w-12 shrink-0" />
    </div>
  );
}
