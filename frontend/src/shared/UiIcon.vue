<script setup>
import {
  Activity, ArrowDownToLine, ArrowLeft, ArrowRight, BarChart3, BookOpen, Building2,
  Check, ChevronDown, ChevronLeft, ChevronRight, CircleAlert, ClipboardCheck,
  Clock3, Database, File, FileText, FolderOpen, History, LayoutDashboard, LoaderCircle,
  LogOut, Menu, Plus, Search, Settings2, ShieldCheck, Sparkles, Upload, Users, X,
  Factory, ListChecks, CalendarDays, Link2, Send, SlidersHorizontal, RefreshCw,
  Columns3, ArrowUpDown, ArrowUp, ArrowDown, Inbox, PanelLeftClose, PanelLeftOpen,
  ClipboardList, CalendarRange, Hammer, TrendingUp, UserCog, Award, Cpu, Library, Bell
} from 'lucide-vue-next'

const props = defineProps({ name: String, size: { type: Number, default: 16 } })
const icons = {
  activity: Activity, download: ArrowDownToLine, back: ArrowLeft, arrow: ArrowRight,
  chart: BarChart3, book: BookOpen, building: Building2, check: Check, down: ChevronDown,
  left: ChevronLeft, right: ChevronRight, alert: CircleAlert, clipboard: ClipboardCheck,
  clock: Clock3, database: Database, file: File, document: FileText, folder: FolderOpen,
  history: History, dashboard: LayoutDashboard, loader: LoaderCircle, logout: LogOut,
  menu: Menu, plus: Plus, search: Search, settings: Settings2, shield: ShieldCheck,
  sparkles: Sparkles, upload: Upload, users: Users, x: X, factory: Factory, checklist: ListChecks,
  calendar: CalendarDays, link: Link2, send: Send, filter: SlidersHorizontal, refresh: RefreshCw,
  columns: Columns3, sort: ArrowUpDown, sortUp: ArrowUp, sortDown: ArrowDown, inbox: Inbox,
  collapse: PanelLeftClose, expand: PanelLeftOpen, plan: ClipboardList, schedule: CalendarRange,
  report: Hammer, progress: TrendingUp, staff: UserCog, skill: Award, model: Cpu, library: Library,
  bell: Bell
}
</script>

<template>
  <component :is="icons[props.name] || File" :size="props.size" :stroke-width="1.75" aria-hidden="true" />
</template>
