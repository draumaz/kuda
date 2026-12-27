export const MAP_STYLES = {
  light: 'https://tiles.openfreemap.org/styles/liberty',
  dark: 'https://tiles.openfreemap.org/styles/dark',
} as const;

export const MODE_COLORS: Record<string, string> = {
  driving: '#4285f4',
  walking: '#2dd4bf',
  cycling: '#f59e0b',
  transit: '#a855f7',
  flying: '#fb7185',
  unknown: '#64748b',
};
