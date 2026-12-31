// @vitest-environment happy-dom
import { describe, expect, it, vi, beforeEach } from 'vitest'
import { flushPromises, mount } from '@vue/test-utils'
import { createPinia, setActivePinia } from 'pinia'
import { createMemoryHistory, createRouter, RouterView } from 'vue-router'
import { defineComponent, h } from 'vue'

const mocks = vi.hoisted(() => ({
  fetchHealth: vi.fn()
}))

vi.mock('@/api/health', () => ({
  fetchHealth: mocks.fetchHealth
}))

import AppShell from '../AppShell.vue'

const StubView = defineComponent({
  name: 'StubView',
  setup() {
    return () => h('div', { class: 'stub-view' }, '页面占位')
  }
})

const ElButtonStub = defineComponent({
  name: 'ElButton',
  props: {
    ariaLabel: String,
    loading: Boolean,
    size: String,
    text: Boolean,
    icon: [Object, Function]
  },
  emits: ['click'],
  setup(props, { slots, emit, attrs }) {
    return () =>
      h(
        'button',
        {
          type: 'button',
          'aria-label': (attrs['aria-label'] as string | undefined) ?? props.ariaLabel,
          onClick: () => emit('click')
        },
        slots.default?.()
      )
  }
})

const ElTagStub = defineComponent({
  name: 'ElTag',
  setup(_, { slots }) {
    return () => h('span', { class: 'el-tag-stub' }, slots.default?.())
  }
})

const ElIconStub = defineComponent({
  name: 'ElIcon',
  setup(_, { slots }) {
    return () => h('span', { class: 'el-icon-stub' }, slots.default?.())
  }
})

const RootHost = defineComponent({
  name: 'RootHost',
  setup() {
    return () => h(RouterView)
  }
})

function createTestRouter() {
  return createRouter({
    history: createMemoryHistory(),
    routes: [
      {
        path: '/',
        component: AppShell,
        redirect: '/dashboard',
        children: [
          { path: 'dashboard', name: 'dashboard', component: StubView, meta: { title: '多云全景监控看板' } },
          { path: 'vfs', name: 'vfs', component: StubView, meta: { title: 'VFS 统一文件工作台' } },
          { path: 'sources', name: 'sources', component: StubView, meta: { title: '异构存储源管理' } },
          { path: 'dedup', name: 'dedup', component: StubView, meta: { title: '重复文件查重清洗' } },
          { path: 'recycle', name: 'recycle', component: StubView, meta: { title: '回收站与操作快照' } }
        ]
      }
    ]
  })
}

async function mountAppShell(initialPath = '/dashboard') {
  const pinia = createPinia()
  setActivePinia(pinia)
  const router = createTestRouter()
  await router.push(initialPath)
  await router.isReady()

  const wrapper = mount(RootHost, {
    global: {
      plugins: [pinia, router],
      stubs: {
        ElButton: ElButtonStub,
        ElTag: ElTagStub,
        ElIcon: ElIconStub
      }
    }
  })

  await flushPromises()
  return { wrapper, router }
}

async function readUtf8File(relativePath: string): Promise<string> {
  const fsModuleId = 'node:fs'
  const urlModuleId = 'node:url'
  const { readFileSync } = (await import(/* @vite-ignore */ fsModuleId)) as {
    readFileSync: (path: string, encoding: 'utf-8') => string
  }
  const { fileURLToPath } = (await import(/* @vite-ignore */ urlModuleId)) as {
    fileURLToPath: (url: URL) => string
  }
  return readFileSync(fileURLToPath(new URL(relativePath, import.meta.url)), 'utf-8')
}

describe('AppShell', () => {
  beforeEach(() => {
    mocks.fetchHealth.mockReset()
    mocks.fetchHealth.mockResolvedValue({ status: 'UP', database: 'UP' })
  })

  it('renders fixed shell regions and toggles sidebar collapse state', async () => {
    const { wrapper } = await mountAppShell('/dashboard')

    expect(wrapper.find('.app-sidebar').exists()).toBe(true)
    expect(wrapper.find('.app-header').exists()).toBe(true)
    const mainEl = wrapper.find('main#main-content.app-main')
    expect(mainEl.exists()).toBe(true)
    expect(wrapper.findAll('.nav-link')).toHaveLength(5)

    const shell = wrapper.find('.app-shell')
    expect(shell.classes()).not.toContain('is-collapsed')

    await wrapper.find('button[aria-label="折叠侧边栏"]').trigger('click')
    expect(shell.classes()).toContain('is-collapsed')

    await wrapper.find('button[aria-label="展开侧边栏"]').trigger('click')
    expect(shell.classes()).not.toContain('is-collapsed')
  })

  it('resets main container scroll on route, dir, and tab changes', async () => {
    const { wrapper, router } = await mountAppShell('/dashboard')
    const mainEl = wrapper.find('main#main-content.app-main').element as HTMLElement

    mainEl.scrollTop = 360
    mainEl.scrollLeft = 40
    await router.push('/sources')
    await flushPromises()
    expect(mainEl.scrollTop).toBe(0)
    expect(mainEl.scrollLeft).toBe(0)

    await router.push('/vfs')
    await flushPromises()
    mainEl.scrollTop = 360
    mainEl.scrollLeft = 40
    await router.push({ path: '/vfs', query: { dir: '12' } })
    await flushPromises()
    expect(mainEl.scrollTop).toBe(0)
    expect(mainEl.scrollLeft).toBe(0)

    await router.push({ path: '/recycle', query: { tab: 'recycle' } })
    await flushPromises()
    mainEl.scrollTop = 360
    mainEl.scrollLeft = 40
    await router.push({ path: '/recycle', query: { tab: 'snapshots' } })
    await flushPromises()
    expect(mainEl.scrollTop).toBe(0)
    expect(mainEl.scrollLeft).toBe(0)
  })

  it('preserves main container scroll when only hash or unrelated query changes', async () => {
    const { wrapper, router } = await mountAppShell('/sources')
    const mainEl = wrapper.find('main#main-content.app-main').element as HTMLElement

    mainEl.scrollTop = 280
    mainEl.scrollLeft = 24
    await router.push('/sources#main-content')
    await flushPromises()
    expect(mainEl.scrollTop).toBe(280)
    expect(mainEl.scrollLeft).toBe(24)

    await router.push({ path: '/sources', query: { foo: 'bar' } })
    await flushPromises()
    expect(mainEl.scrollTop).toBe(280)
    expect(mainEl.scrollLeft).toBe(24)
  })

  it('keeps viewport-locked scroll layout CSS contracts', async () => {
    const appShellSource = await readUtf8File('../AppShell.vue')
    const mainCssSource = await readUtf8File('../../styles/main.css')

    expect(appShellSource).toContain('grid-template-rows: minmax(0, 1fr);')
    expect(appShellSource).toContain('block-size: 100dvb;')
    expect(appShellSource).not.toContain('min-block-size: 100dvb;')
    expect(appShellSource).toContain('grid-template-rows: minmax(var(--header-height), auto) minmax(0, 1fr);')

    const appSidebarBlock = appShellSource.match(/\.app-sidebar\s*\{[^}]*\}/)?.[0] ?? ''
    expect(appSidebarBlock).toContain('min-block-size: 0;')
    expect(appSidebarBlock).toContain('overflow: clip;')
    expect(appSidebarBlock).not.toContain('overflow-y: auto;')

    const brandBlock = appShellSource.match(/\.brand\s*\{[^}]*\}/)?.[0] ?? ''
    expect(brandBlock).toContain('flex-shrink: 0;')

    const sidebarNavBlock = appShellSource.match(/\.sidebar-nav\s*\{[^}]*\}/)?.[0] ?? ''
    expect(sidebarNavBlock).toContain('overflow-y: auto;')
    expect(sidebarNavBlock).toContain('min-block-size: 0;')

    const appBodyBlock = appShellSource.match(/\.app-body\s*\{[^}]*\}/)?.[0] ?? ''
    expect(appBodyBlock).toContain('min-block-size: 0;')

    const appMainBlock = appShellSource.match(/\.app-main\s*\{[^}]*\}/)?.[0] ?? ''
    expect(appMainBlock).toContain('min-block-size: 0;')
    expect(appMainBlock).toContain('overflow-y: auto;')

    expect(mainCssSource).toContain('block-size: 100%;')
    expect(mainCssSource).not.toContain('min-block-size: 100dvb;')
    expect(mainCssSource).toMatch(/body\s*\{[^}]*overflow:\s*clip;/)
  })
})
