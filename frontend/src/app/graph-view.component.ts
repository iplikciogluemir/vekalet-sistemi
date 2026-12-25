import { Component, computed, input } from '@angular/core';
import { GraphEdge, GraphNode, GraphSnapshot } from './models';

interface PositionedNode extends GraphNode {
  x: number;
  y: number;
  color: string;
}

interface PositionedEdge extends GraphEdge {
  x1: number;
  y1: number;
  x2: number;
  y2: number;
  midX: number;
  midY: number;
  stroke: string;
  dashed: boolean;
}

@Component({
  selector: 'app-graph-view',
  standalone: true,
  template: `
    <div class="graph-shell">
      <div class="graph-legend">
        <span><i class="dot tl"></i> TEAM_LEAD</span>
        <span><i class="dot po"></i> PO</span>
        <span><i class="dot usr"></i> USER</span>
        <span class="sep">|</span>
        <span><i class="line active"></i> Aktif Vekalet</span>
        <span><i class="line scheduled"></i> Planlı</span>
        <span><i class="line inactive"></i> Süresi Dolmuş / İptal</span>
      </div>

      @if (positionedNodes().length === 0) {
        <div class="graph-empty">
          Neo4j üzerinde henüz görüntülenecek <code>(:Person)</code> düğümü bulunmuyor.
        </div>
      } @else {
        <svg viewBox="0 0 760 280" class="graph-svg" role="img" aria-label="Neo4j Vekalet Yetki Grafiği">
          <defs>
            <marker id="arrow-active" markerWidth="10" markerHeight="10" refX="26" refY="3" orient="auto">
              <path d="M0,0 L0,6 L9,3 z" fill="#10b981" />
            </marker>
            <marker id="arrow-scheduled" markerWidth="10" markerHeight="10" refX="26" refY="3" orient="auto">
              <path d="M0,0 L0,6 L9,3 z" fill="#f59e0b" />
            </marker>
            <marker id="arrow-inactive" markerWidth="10" markerHeight="10" refX="26" refY="3" orient="auto">
              <path d="M0,0 L0,6 L9,3 z" fill="#64748b" />
            </marker>
          </defs>

          @for (edge of positionedEdges(); track edge.delegationId) {
            <g>
              <path
                [attr.d]="'M ' + edge.x1 + ' ' + edge.y1 + ' Q ' + edge.midX + ' ' + edge.midY + ' ' + edge.x2 + ' ' + edge.y2"
                fill="none"
                [attr.stroke]="edge.stroke"
                [attr.stroke-width]="edge.effectiveStatus === 'ACTIVE' ? 2.6 : 1.6"
                [attr.stroke-dasharray]="edge.dashed ? '6 5' : null"
                [attr.marker-end]="edge.effectiveStatus === 'ACTIVE' ? 'url(#arrow-active)' : (edge.effectiveStatus === 'SCHEDULED' ? 'url(#arrow-scheduled)' : 'url(#arrow-inactive)')"
              />
              <rect
                [attr.x]="edge.midX - 46"
                [attr.y]="edge.midY - 12"
                width="92"
                height="20"
                rx="10"
                fill="#0f172a"
                [attr.stroke]="edge.stroke"
                stroke-width="1"
              />
              <text
                [attr.x]="edge.midX"
                [attr.y]="edge.midY + 2"
                text-anchor="middle"
                fill="#e2e8f0"
                font-size="9.5"
                font-family="JetBrains Mono, monospace">
                {{ edge.effectiveStatus }}
              </text>
            </g>
          }

          @for (node of positionedNodes(); track node.userId) {
            <g class="graph-node">
              <circle
                [attr.cx]="node.x"
                [attr.cy]="node.y"
                r="24"
                fill="#0f172a"
                [attr.stroke]="node.color"
                stroke-width="3"
              />
              <text
                [attr.x]="node.x"
                [attr.y]="node.y + 4"
                text-anchor="middle"
                fill="#f8fafc"
                font-size="11"
                font-weight="600">
                #{{ node.userId }}
              </text>
              <text
                [attr.x]="node.x"
                [attr.y]="node.y + 40"
                text-anchor="middle"
                fill="#f1f5f9"
                font-size="11.5"
                font-weight="600">
                {{ node.username }}
              </text>
              <text
                [attr.x]="node.x"
                [attr.y]="node.y + 54"
                text-anchor="middle"
                [attr.fill]="node.color"
                font-size="9.5"
                font-family="JetBrains Mono, monospace">
                {{ node.role }}
              </text>
            </g>
          }
        </svg>
      }
    </div>
  `,
  styles: [`
    .graph-shell {
      background: rgba(15, 23, 42, 0.72);
      border: 1px solid var(--border);
      border-radius: 12px;
      padding: 14px;
    }
    .graph-legend {
      display: flex;
      flex-wrap: wrap;
      align-items: center;
      gap: 14px;
      font-size: 12px;
      color: var(--text-muted);
      margin-bottom: 10px;
    }
    .graph-legend span {
      display: inline-flex;
      align-items: center;
      gap: 6px;
    }
    .sep { opacity: 0.35; }
    .dot {
      width: 10px;
      height: 10px;
      border-radius: 50%;
      display: inline-block;
    }
    .dot.tl { background: #818cf8; }
    .dot.po { background: #10b981; }
    .dot.usr { background: #38bdf8; }
    .line {
      width: 18px;
      height: 3px;
      border-radius: 2px;
      display: inline-block;
    }
    .line.active { background: #10b981; }
    .line.scheduled { background: #f59e0b; }
    .line.inactive { background: #64748b; }
    .graph-svg {
      width: 100%;
      height: 270px;
      display: block;
    }
    .graph-empty {
      padding: 40px 16px;
      text-align: center;
      color: var(--text-muted);
      font-size: 13px;
    }
  `],
})
export class GraphViewComponent {
  readonly snapshot = input<GraphSnapshot | null>(null);

  readonly positionedNodes = computed<PositionedNode[]>(() => {
    const snap = this.snapshot();
    if (!snap || !snap.nodes.length) return [];

    const tls = snap.nodes.filter((n) => n.role === 'TEAM_LEAD');
    const pos = snap.nodes.filter((n) => n.role === 'PO');
    const others = snap.nodes.filter((n) => n.role !== 'TEAM_LEAD' && n.role !== 'PO');

    const result: PositionedNode[] = [];
    const placeColumn = (list: GraphNode[], x: number, color: string) => {
      const gap = 240 / Math.max(list.length, 1);
      list.forEach((n, idx) => {
        const y = Math.round(45 + gap * idx + gap / 2 - 20);
        result.push({ ...n, x, y: Math.min(Math.max(y, 45), 215), color });
      });
    };

    placeColumn(tls, 130, '#818cf8');
    placeColumn(pos, 410, '#10b981');
    placeColumn(others, 650, '#38bdf8');
    return result;
  });

  readonly positionedEdges = computed<PositionedEdge[]>(() => {
    const snap = this.snapshot();
    if (!snap) return [];

    const byId = new Map(this.positionedNodes().map((n) => [n.userId, n]));
    return snap.edges
      .map((edge, index) => {
        const from = byId.get(edge.fromUserId);
        const to = byId.get(edge.toUserId);
        if (!from || !to) return null;

        const curveOffset = ((index % 3) - 1) * 26;
        const midX = (from.x + to.x) / 2;
        const midY = (from.y + to.y) / 2 + curveOffset;
        const stroke =
          edge.effectiveStatus === 'ACTIVE'
            ? '#10b981'
            : edge.effectiveStatus === 'SCHEDULED'
            ? '#f59e0b'
            : '#64748b';
        return {
          ...edge,
          x1: from.x,
          y1: from.y,
          x2: to.x,
          y2: to.y,
          midX,
          midY,
          stroke,
          dashed: edge.effectiveStatus !== 'ACTIVE',
        };
      })
      .filter((e): e is PositionedEdge => e !== null);
  });
}
