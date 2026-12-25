import { CommonModule } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { forkJoin } from 'rxjs';
import { ApiService } from './api.service';
import { GraphViewComponent } from './graph-view.component';
import {
  AuditEvent,
  AuthorityCheckResponse,
  DelegationView,
  GraphSnapshot,
  ProtectedActionResponse,
  RoleName,
  UserSummary,
  WelcomeInfo,
} from './models';

const TOKEN_KEY = 'vekalet_jwt_token';

@Component({
  selector: 'app-root',
  standalone: true,
  imports: [CommonModule, FormsModule, GraphViewComponent],
  templateUrl: './app.component.html',
  styleUrl: './app.component.css',
})
export class AppComponent implements OnInit {
  private readonly api = inject(ApiService);

  // Auth & Welcome state
  readonly welcome = signal<WelcomeInfo | null>(null);
  readonly token = signal<string | null>(localStorage.getItem(TOKEN_KEY));
  readonly currentUser = signal<UserSummary | null>(null);
  readonly authTab = signal<'login' | 'register'>('login');
  readonly busy = signal(false);

  // Toast notifications
  readonly feedback = signal<{ type: 'success' | 'error'; message: string } | null>(null);

  // Dashboard data
  readonly users = signal<UserSummary[]>([]);
  readonly delegations = signal<DelegationView[]>([]);
  readonly graph = signal<GraphSnapshot | null>(null);
  readonly auditEvents = signal<AuditEvent[]>([]);
  readonly authorityResult = signal<AuthorityCheckResponse | null>(null);
  readonly protectedResult = signal<ProtectedActionResponse | null>(null);

  // Computed KPIs
  readonly activeDelegationCount = computed(
    () => this.delegations().filter((d) => d.effectiveStatus === 'ACTIVE').length
  );
  readonly isTeamLead = computed(() => this.currentUser()?.role === 'TEAM_LEAD');

  // Forms
  loginForm = { username: 'tl', password: 'Demo1234!' };
  registerForm: {
    username: string;
    firstName: string;
    lastName: string;
    email: string;
    password: string;
    role: RoleName;
  } = {
    username: '',
    firstName: '',
    lastName: '',
    email: '',
    password: '',
    role: 'PO',
  };

  delegationForm = {
    toUserId: 0,
    startDate: this.toLocalDateTimeInput(new Date(Date.now() - 5 * 60_000)),
    endDate: this.toLocalDateTimeInput(new Date(Date.now() + 24 * 60 * 60_000)),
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
        error: () => this.logout(),
      });
    }
  }

  fillDemo(username: string): void {
    this.authTab.set('login');
    this.loginForm = { username, password: 'Demo1234!' };
  }

  submitLogin(): void {
    this.busy.set(true);
    this.feedback.set(null);
    this.api.login(this.loginForm).subscribe({
      next: (res) => {
        this.saveSession(res.token, res.user);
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
    this.busy.set(true);
    this.feedback.set(null);
    this.api.register(this.registerForm).subscribe({
      next: (res) => {
        this.saveSession(res.token, res.user);
        this.showMessage(
          'success',
          `${res.user.fullName} H2 veritabanına ve Neo4j (:Person) düğümüne (#${res.user.id}) kaydedildi.`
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
    localStorage.removeItem(TOKEN_KEY);
    this.token.set(null);
    this.currentUser.set(null);
    this.authorityResult.set(null);
    this.protectedResult.set(null);
    this.feedback.set(null);
  }

  refreshDashboard(): void {
    const jwt = this.token();
    if (!jwt) return;
    this.busy.set(true);

    forkJoin({
      users: this.api.listUsers(jwt),
      delegations: this.api.listDelegations(jwt),
      graph: this.api.graphSnapshot(jwt),
      audit: this.api.recentAudit(jwt, 20),
    }).subscribe({
      next: ({ users, delegations, graph, audit }) => {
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
        this.busy.set(false);
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Veriler yüklenemedi.'));
      },
    });
  }

  submitDelegation(): void {
    const jwt = this.token();
    if (!jwt) return;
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
        this.showMessage('error', this.extractError(err, 'Vekalet verilemedi.'));
        this.reloadAuditOnly();
      },
    });
  }

  revoke(delegationId: string): void {
    const jwt = this.token();
    if (!jwt) return;
    this.busy.set(true);
    this.api.revokeDelegation(jwt, delegationId).subscribe({
      next: () => {
        this.showMessage('success', 'Vekalet Neo4j üzerinde REVOKED olarak güncellendi.');
        this.refreshDashboard();
      },
      error: (err) => {
        this.busy.set(false);
        this.showMessage('error', this.extractError(err, 'Vekalet iptal edilemedi.'));
      },
    });
  }

  runAuthorityCheck(): void {
    const jwt = this.token();
    if (!jwt) return;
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
        this.showMessage('error', this.extractError(err, 'Yetki sorgusu başarısız.'));
      },
    });
  }

  runProtectedAction(): void {
    const jwt = this.token();
    if (!jwt) return;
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
          this.showMessage('error', this.extractError(err, 'Korumalı işlem reddedildi (403).'));
          this.reloadAuditOnly();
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

  private saveSession(jwt: string, user: UserSummary): void {
    localStorage.setItem(TOKEN_KEY, jwt);
    this.token.set(jwt);
    this.currentUser.set(user);
  }

  private showMessage(type: 'success' | 'error', message: string): void {
    this.feedback.set({ type, message });
  }

  private extractError(err: unknown, fallback: string): string {
    const e = err as { error?: { detail?: string; message?: string }; message?: string };
    return e?.error?.detail || e?.error?.message || e?.message || fallback;
  }

  private toLocalDateTimeInput(date: Date): string {
    const pad = (n: number) => String(n).padStart(2, '0');
    return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}T${pad(
      date.getHours()
    )}:${pad(date.getMinutes())}`;
  }

  private normalizeIso(val: string): string {
    return val.length === 16 ? `${val}:00` : val;
  }
}
