import { AppShell } from "@/components/AppShell";
import { DesignerProfileOnboarding } from "@/components/designers/DesignerProfileOnboarding";
import { DesignWorkshopDraftBanner } from "@/components/designworkshop/LazyDraftSyncBanner";
import { AppUpdateWatcher } from "@/components/dialogs/AppUpdateDialog";
import { ConfirmProvider } from "@/components/dialogs/ConfirmDialog";
import { OfflineWatcher } from "@/components/dialogs/OfflineDialog";
import { OutboxBanner } from "@/components/LazyOutboxBanner";
import { UnsavedChangesProvider } from "@/components/UnsavedChangesGuard";

export default function ProtectedLayout({ children }: { children: React.ReactNode }) {
  return (
    <ConfirmProvider>
      <UnsavedChangesProvider>
        <AppShell>
          <OutboxBanner />
          <DesignWorkshopDraftBanner />
          {children}
        </AppShell>
      </UnsavedChangesProvider>
      <AppUpdateWatcher />
      <OfflineWatcher />
      <DesignerProfileOnboarding />
    </ConfirmProvider>
  );
}
