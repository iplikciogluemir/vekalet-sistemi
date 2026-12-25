export interface DemoAccountHint {
  username: string;
  label: string;
  cssClass: string;
}

export interface DevToolLink {
  label: string;
  url: string;
}

export interface AppEnvironment {
  production: boolean;
  showDemoCredentials: boolean;
  defaultDemoUsername: string;
  defaultDemoPassword: string;
  demoAccounts: DemoAccountHint[];
  devToolLinks: DevToolLink[];
}
