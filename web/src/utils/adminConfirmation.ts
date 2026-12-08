import { shallowRef } from "vue";

interface Confirmation {
    title: string;
    message: string;
    confirmLabel: string;
}

interface PendingConfirmation extends Confirmation {
    resolve: (confirmed: boolean) => void;
}

export const pendingConfirmation = shallowRef<PendingConfirmation>();

export function confirmAdmin(options: Confirmation): Promise<boolean> {
    if (pendingConfirmation.value) return Promise.resolve(false);
    return new Promise((resolve) => {
        pendingConfirmation.value = { ...options, resolve };
    });
}

export function finishAdminConfirmation(confirmed: boolean) {
    const pending = pendingConfirmation.value;
    pendingConfirmation.value = undefined;
    pending?.resolve(confirmed);
}
