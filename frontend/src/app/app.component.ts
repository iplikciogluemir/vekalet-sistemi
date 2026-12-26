import { CommonModule } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { forkJoin } from 'rxjs';
import { ApiService } from './api.service';
import { GraphViewComponent } from './graph-view.component';
import { environment } from '../environments/environment';
import {
  AuditEvent,
  AuthorityCheckResponse,
  DelegationView,
  GraphSnapshot,
  MfaSetupResponse,
  OrganizationSummary,
  ProtectedActionResponse,
  RoleName,
  UserSummary,
  WelcomeInfo,
} from './models';

const TOKEN_KEY = 'vekalet_jwt_session';
const REFRESH_KEY = 'vekalet_refresh_session';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule, GraphViewComponent],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css',
})
export class AppComponent implements OnInit {
  private readonly api = inject(ApiService);
  readonly env = environment;

  // Auth & Welcome state (sessionStorage reduces cross-session token persistence)
  readonly welcome = signal<WelcomeInfo | null>(null);
  readonly token = signal<string | null>(sessionStorage.getItem(TOKEN_KEY));
  readonly refreshToken = signal<string | null>(sessionStorage.getItem(REFRESH_KEY));
  readonly currentUser = signal<UserSummary | null>(null);
  readonly currentOrg = signal<OrganizationSummary | null>(null);
  readonly mfaSetupData = signal<MfaSetupResponse | null>(null);
  readonly authTab = signal<'login' | 'register' | 'reset'>('login');
  readonly busy = signal(false);
  private refreshingSession = false;

  // Toast notifications
  readonly feedback = signal<{ type: 'success' | 'error'; message: string } | null>(null);

  // Dashboard data
  readonly users = signal<UserSummary[]>([]);
  readonly delegations = signal<DelegationView[]>([]);
  readonly graph = signal<GraphSnapshot | null>(null);
  readonly auditEvents = signal<AuditEvent[]>([]);
  readonly authorityResult = signal<AuthorityCheckResponse | null>(null);
  readonly protectedResult = signal<ProtectedActionResponse | null>(null);

  // Filters & inline revocation confirmation
  readonly statusFilter = signal<'ALL' | 'ACTIVE' | 'PENDING_APPROVAL' | 'SCHEDULED' | 'EXPIRED' | 'REVOKED' | 'REJECTED'>('ALL');
  readonly searchQuery = signal('');
  readonly pendingRevokeId = signal<string | null>(null);

  // Computed KPIs & filtered list
  readonly activeDelegationCount = computed(
    () => this.delegations().filter((d) => d.effectiveStatus === 'ACTIVE').length
  );
  readonly isTeamLead = computed(() => this.currentUser()?.role === 'TEAM_LEAD');
  readonly isAdmin = computed(() => this.currentUser()?.role === 'ADMIN');

  readonly filteredDelegations = computed(() => {
    const status = this.statusFilter();
    const q = this.searchQuery().trim().toLowerCase();
    return this.delegations().filter((d) => {
      if (status !== 'ALL' && d.effectiveStatus !== status) {
        return false;
      }
      if (!q) return true;
      return (
        d.fromUsername.toLowerCase().includes(q) ||
        d.fromFullName.toLowerCase().includes(q) ||
        d.toUsername.toLowerCase().includes(q) ||
        d.toFullName.toLowerCase().includes(q) ||
        d.reason.toLowerCase().includes(q)
      );
    });
  });

  // Forms (UTC canonical inputs matching backend Clock.systemUTC())
  loginForm = {
    username: environment.defaultDemoUsername,
    password: environment.defaultDemoPassword,
    totpCode: '',
  };

  passwordForm = {
    currentPassword: '',
    newPassword: '',
  };

  mfaCodeInput = '';
  mfaDisableForm = {
    password: '',
    totpCode: '',
  };
  resetRequestEmail = '';
  resetConfirmForm = {
    token: '',
    newPassword: '',
  };
  registerForm = {
    username: '',
    firstName: '',
    lastName: '',
    email: '',
    password: '',
  };

  adminRoleForm: { userId: number; role: RoleName; reason: string } = {
    userId: 0,
    role: 'PO',
    reason: 'Kurumsal rol atamasi',
  };

  delegationForm = {
    toUserId: 0,
    startDate: this.toUtcDateTimeInput(new Date(Date.now() - 5 * 60_000)),
    endDate: this.toUtcDateTimeInput(new Date(Date.now() + 24 * 60 * 60_000)),
    reason: 'Yıllık izin / operasyonel vekalet devri',
  };

  checkForm = {
    userId: 0,
    at: '',
  };

  protectedActionForm = {
    actionName: 'PROD_RELEASE_APPROVAL',
    targetResource: 'core-banking-api v3.2',
  };

  ngOnInit(): void {
    const params = new URLSearchParams(window.location.search);
    const resetTokenParam = params.get('resetToken');
    if (resetTokenParam) {
      this.resetConfirmForm.token = resetTokenParam;
      this.authTab.set('reset');
      // Immediately strip resetToken from browser address bar & history (prevents Referer/history leaks)
      window.history.replaceState({}, document.title, window.location.pathname);
    }

    this.api.welcome().subscribe({
      next: (info) => this.welcome.set(info),
      error: () => {
        // Backend may still be booting
      },
    });

    const saved = this.token();
    if (saved) {
      this.api.me(saved).subscribe({
        next: (user) => {
          this.currentUser.set(user);
          this.refreshDashboard();
        },
        error: () => this.tryRefreshSession(),
      });
    } else if (this.refreshToken()) {
      this.tryRefreshSession();
    }
  }

  fillDemo(username: string): void {
    if (!environment.showDemoCredentials) return;
    this.authTab.set('login');
    this.loginForm = { username, password: environment.defaultDemoPassword, totpCode: '' };
  }

  submitLogin(): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.feedback.set(null);
    const payload = {
      username: this.loginForm.username,
      password: this.loginForm.password,
      totpCode: this.loginForm.totpCode?.trim() || undefined,
    };
    this.api.login(payload).subscribe({
      next: (res) => {
        this.saveSession(res.token, res.refreshToken, res.user);
        this.showMessage('success', `Hoş geldin, ${res.user.fullName} (${res.user.role})`);
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Giriş başarısız.'));
      },
    });
  }

  submitRegister(): void {
    if (this.busy()) return;
    this.busy.set(true);
    this.feedback.set(null);
    this.api.register(this.registerForm).subscribe({
      next: (res) => {
        this.saveSession(res.token, res.refreshToken, res.user);
        this.showMessage(
          'success',
          `${res.user.fullName} USER rolüyle kaydedildi ve Neo4j projection outbox'a eklendi (#${res.user.id}).`
        );
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Kayıt başarısız.'));
      },
    });
  }

  logout(): void {
    const jwt = this.token();
    if (jwt) {
      this.api.logout(jwt).subscribe({
        complete: () => this.clearClientSession('Oturum kapatıldı ve JWT sunucuda iptal edildi.'),
        error: () => this.clearClientSession(),
      });
    } else {
      this.clearClientSession();
    }
  }

  refreshDashboard(): void {
    const jwt = this.token();
    if (!jwt) return;
    this.busy.set(true);

    forkJoin({
      org: this.api.currentOrganization(jwt),
      users: this.api.listUsers(jwt),
      delegations: this.api.listDelegations(jwt),
      graph: this.api.graphSnapshot(jwt),
      audit: this.api.recentAudit(jwt, 20),
    }).subscribe({
      next: ({ org, users, delegations, graph, audit }) => {
        this.currentOrg.set(org);
        this.users.set(users);
        this.delegations.set(delegations);
        this.graph.set(graph);
        this.auditEvents.set(audit);

        const defaultPo = users.find((u) => u.role === 'PO');
        if (!this.delegationForm.toUserId && defaultPo) {
          this.delegationForm.toUserId = defaultPo.id;
        }
        if (!this.checkForm.userId && (defaultPo || users[0])) {
          this.checkForm.userId = (defaultPo ?? users[0]).id;
        }
        if (!this.adminRoleForm.userId) {
          const nonAdmin = users.find((u) => u.id !== this.currentUser()?.id);
          if (nonAdmin) this.adminRoleForm.userId = nonAdmin.id;
        }
        this.busy.set(false);
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Veriler yüklenemedi.');
      },
    });
  }

  submitDelegation(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);

    const payload = {
      toUserId: Number(this.delegationForm.toUserId),
      startDate: this.normalizeIso(this.delegationForm.startDate),
      endDate: this.normalizeIso(this.delegationForm.endDate),
      reason: this.delegationForm.reason,
    };

    this.api.createDelegation(jwt, payload).subscribe({
      next: (created) => {
        this.showMessage(
          'success',
          `Vekalet Neo4j üzerinde oluşturuldu: ${created.fromUsername} → ${created.toUsername} (${created.effectiveStatus})`
        );
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Vekalet verilemedi.');
        this.reloadAuditOnly();
      },
    });
  }

  canRevoke(delegation: DelegationView): boolean {
    const me = this.currentUser();
    return Boolean(
      me &&
      delegation.storedStatus === 'ACTIVE' &&
      delegation.approvalStatus !== 'REJECTED' &&
      (me.role === 'ADMIN' || (me.role === 'TEAM_LEAD' && delegation.fromUserId === me.id))
    );
  }

  requestRevoke(delegationId: string): void {
    this.pendingRevokeId.set(delegationId);
  }

  cancelRevoke(): void {
    this.pendingRevokeId.set(null);
  }

  confirmRevoke(delegationId: string): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.pendingRevokeId.set(null);

    this.api.revokeDelegation(jwt, delegationId, 'Dashboard uzerinden iptal edildi').subscribe({
      next: () => {
        this.showMessage('success', 'Vekalet Neo4j üzerinde REVOKED olarak güncellendi.');
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Vekalet iptal edilemedi.');
      },
    });
  }

  runAuthorityCheck(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);

    const atParam = this.checkForm.at ? this.normalizeIso(this.checkForm.at) : undefined;
    this.api.checkAuthority(jwt, Number(this.checkForm.userId) || undefined, atParam).subscribe({
      next: (res) => {
        this.authorityResult.set(res);
        this.busy.set(false);
        this.reloadAuditOnly();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Yetki sorgusu başarısız.');
      },
    });
  }

  runProtectedAction(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.protectedResult.set(null);

    this.api
      .executeProtectedAction(
        jwt,
        this.protectedActionForm.actionName,
        this.protectedActionForm.targetResource
      )
      .subscribe({
        next: (res) => {
          this.protectedResult.set(res);
          this.showMessage('success', res.message);
          this.busy.set(false);
          this.reloadAuditOnly();
        },
        error: (err) => {
          this.busy.set(false);
          this.handleApiError(err, 'Korumalı işlem reddedildi (403).');
          this.reloadAuditOnly();
        },
      });
  }

  submitAdminRoleChange(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api
      .adminChangeRole(jwt, Number(this.adminRoleForm.userId), this.adminRoleForm.role, this.adminRoleForm.reason)
      .subscribe({
        next: (updated) => {
          this.showMessage(
            'success',
            `${updated.username} rolü ${updated.role} olarak güncellendi (eski JWT'ler geçersiz kılındı, Neo4j outbox senkronize edildi).`
          );
          this.refreshDashboard();
        },
        error: (err) => {
          this.busy.set(false);
          this.handleApiError(err, 'Rol güncellenemedi.');
        },
      });
  }

  adminToggleEnabled(user: UserSummary): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api
      .adminChangeStatus(jwt, user.id, !user.enabled, 'Admin paneli uzerinden durum degisikligi')
      .subscribe({
        next: (updated) => {
          this.showMessage(
            'success',
            `${updated.username} hesabı ${updated.enabled ? 'AKTİF' : 'PASİF'} yapıldı.`
          );
          this.refreshDashboard();
        },
        error: (err) => {
          this.busy.set(false);
          this.handleApiError(err, 'Hesap durumu güncellenemedi.');
        },
      });
  }

  adminForceLogout(user: UserSummary): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.adminForceLogout(jwt, user.id).subscribe({
      next: (updated) => {
        this.showMessage('success', `${updated.username} kullanıcısının tüm JWT oturumları sonlandırıldı.`);
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Zorunlu çıkış başarısız.');
      },
    });
  }

  adminReconcile(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.adminReconcileGraph(jwt).subscribe({
      next: (report) => {
        this.showMessage(
          'success',
          `Neo4j uzlaştırıldı: ${report['syncedUsers']} kullanıcı, ${report['syncedDelegations']} vekalet senkronize edildi.`
        );
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Neo4j uzlaştırma başarısız.');
      },
    });
  }

  canApprove(delegation: DelegationView): boolean {
    const me = this.currentUser();
    return Boolean(
      me &&
      (me.role === 'ADMIN' || me.role === 'TEAM_LEAD') &&
      delegation.approvalStatus === 'PENDING_APPROVAL' &&
      delegation.fromUserId !== me.id
    );
  }

  approveDelegation(delegationId: string): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.approveDelegation(jwt, delegationId).subscribe({
      next: () => {
        this.showMessage('success', 'Vekalet talebi onaylandı ve Neo4j projection oluşturuldu.');
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Vekalet onaylanamadı.');
      },
    });
  }

  rejectDelegation(delegationId: string): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.rejectDelegation(jwt, delegationId, 'Onaylayici tarafindan reddedildi').subscribe({
      next: () => {
        this.showMessage('success', 'Vekalet talebi reddedildi.');
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Vekalet reddedilemedi.');
      },
    });
  }

  submitPasswordChange(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.changePassword(jwt, this.passwordForm.currentPassword, this.passwordForm.newPassword).subscribe({
      next: () => {
        this.passwordForm = { currentPassword: '', newPassword: '' };
        this.busy.set(false);
        this.clearClientSession('Şifreniz güncellendi; güvenlik gereği yeni şifrenizle tekrar giriş yapın.');
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'Şifre değiştirilemedi.', false);
      },
    });
  }

  startMfaSetup(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.setupMfa(jwt).subscribe({
      next: (data) => {
        this.mfaSetupData.set(data);
        this.busy.set(false);
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'MFA kurulumu başlatılamadı.');
      },
    });
  }

  confirmMfaEnable(): void {
    const jwt = this.token();
    if (!jwt || this.busy() || !this.mfaCodeInput.trim()) return;
    this.busy.set(true);
    this.api.enableMfa(jwt, this.mfaCodeInput.trim()).subscribe({
      next: (updated) => {
        this.currentUser.set(updated);
        this.mfaSetupData.set(null);
        this.mfaCodeInput = '';
        this.busy.set(false);
        this.showMessage('success', 'TOTP MFA hesabınızda etkinleştirildi.');
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'TOTP kodu doğrulanamadı.');
      },
    });
  }

  confirmMfaDisable(): void {
    const jwt = this.token();
    if (!jwt || this.busy() || !this.mfaDisableForm.password || !this.mfaDisableForm.totpCode.trim()) return;
    this.busy.set(true);
    this.api.disableMfa(jwt, this.mfaDisableForm.password, this.mfaDisableForm.totpCode.trim()).subscribe({
      next: () => {
        this.mfaDisableForm = { password: '', totpCode: '' };
        this.busy.set(false);
        this.clearClientSession('MFA devre dışı bırakıldı ve güvenlik gereği oturumunuz sonlandırıldı. Tekrar giriş yapın.');
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'MFA kapatılamadı.', false);
      },
    });
  }

  submitPasswordResetRequest(): void {
    if (this.busy() || !this.resetRequestEmail.trim()) return;
    this.busy.set(true);
    this.api.requestPasswordReset(this.resetRequestEmail.trim()).subscribe({
      next: (res) => {
        this.busy.set(false);
        this.showMessage('success', res.message);
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Şifre sıfırlama talebi gönderilemedi.'));
      },
    });
  }

  submitPasswordResetConfirm(): void {
    if (this.busy() || !this.resetConfirmForm.token.trim() || !this.resetConfirmForm.newPassword) return;
    this.busy.set(true);
    this.api.confirmPasswordReset(this.resetConfirmForm.token.trim(), this.resetConfirmForm.newPassword).subscribe({
      next: () => {
        this.resetConfirmForm = { token: '', newPassword: '' };
        this.busy.set(false);
        this.authTab.set('login');
        this.showMessage('success', 'Şifreniz sıfırlandı. Yeni şifrenizle giriş yapabilirsiniz.');
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Şifre sıfırlama onaylanamadı.'));
      },
    });
  }

  downloadAuditCsv(): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.api.exportAuditCsv(jwt).subscribe({
      next: (csv) => {
        const blob = new Blob([csv], { type: 'text/csv;charset=utf-8;' });
        const url = URL.createObjectURL(blob);
        const a = document.createElement('a');
        a.href = url;
        a.download = 'vekalet-audit-export.csv';
        a.click();
        URL.revokeObjectURL(url);
        this.reloadAuditOnly();
      },
      error: (err) => this.handleApiError(err, 'CSV dışa aktarma başarısız.'),
    });
  }

  adminResetMfa(user: UserSummary): void {
    const jwt = this.token();
    if (!jwt || this.busy()) return;
    this.busy.set(true);
    this.api.adminResetMfa(jwt, user.id).subscribe({
      next: () => {
        this.showMessage('success', `${user.username} için MFA sıfırlandı.`);
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.handleApiError(err, 'MFA sıfırlanamadı.');
      },
    });
  }

  private reloadAuditOnly(): void {
    const jwt = this.token();
    if (!jwt) return;
    this.api.recentAudit(jwt, 20).subscribe({
      next: (events) => this.auditEvents.set(events),
    });
  }

  private saveSession(jwt: string, refresh: string, user: UserSummary): void {
    sessionStorage.setItem(TOKEN_KEY, jwt);
    if (refresh) sessionStorage.setItem(REFRESH_KEY, refresh);
    this.token.set(jwt);
    this.refreshToken.set(refresh || null);
    this.currentUser.set(user);
  }

  private clearClientSession(notice?: string): void {
    sessionStorage.removeItem(TOKEN_KEY);
    sessionStorage.removeItem(REFRESH_KEY);
    this.token.set(null);
    this.refreshToken.set(null);
    this.currentUser.set(null);
    this.currentOrg.set(null);
    this.mfaSetupData.set(null);
    this.users.set([]);
    this.delegations.set([]);
    this.graph.set(null);
    this.auditEvents.set([]);
    this.authorityResult.set(null);
    this.protectedResult.set(null);
    this.pendingRevokeId.set(null);
    this.feedback.set(notice ? { type: 'success', message: notice } : null);
  }

  private tryRefreshSession(): void {
    const rt = this.refreshToken();
    if (!rt || this.refreshingSession) {
      this.clearClientSession();
      return;
    }
    this.refreshingSession = true;
    this.api.refresh(rt).subscribe({
      next: (res) => {
        this.refreshingSession = false;
        this.saveSession(res.token, res.refreshToken, res.user);
        this.showMessage('success', 'Oturumunuz refresh token rotasyonu ile otomatik yenilendi.');
        this.refreshDashboard();
      },
      error: () => {
        this.refreshingSession = false;
        this.clearClientSession();
        this.showMessage('error', 'Oturumunuzun süresi doldu veya iptal edildi. Lütfen tekrar giriş yapın.');
      },
    });
  }

  private handleApiError(err: unknown, fallback: string, allowRefresh = true): void {
    const status = (err as { status?: number })?.status;
    if (status === 401) {
      if (allowRefresh && this.refreshToken() && !this.refreshingSession) {
        this.tryRefreshSession();
        return;
      }
      if (allowRefresh) {
        this.clearClientSession();
        this.showMessage('error', 'Oturumunuzun süresi doldu veya iptal edildi. Lütfen tekrar giriş yapın.');
        return;
      }
    }
    this.showMessage('error', this.extractError(err, fallback));
  }

  private showMessage(type: 'success' | 'error', message: string): void {
    this.feedback.set({ type, message });
  }

  private extractError(err: unknown, fallback: string): string {
    const e = err as { error?: { detail?: string; message?: string }; message?: string };
    return e?.error?.detail || e?.error?.message || fallback;
  }

  private toUtcDateTimeInput(date: Date): string {
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${date.getUTCFullYear()}-${pad(date.getUTCMonth() + 1)}-${pad(date.getUTCDate())}T${pad(
      date.getUTCHours()
    )}:${pad(date.getUTCMinutes())}`;
  }

  private normalizeIso(val: string): string {
    return val.length === 16 ? `${val}:00` : val;
  }
}
