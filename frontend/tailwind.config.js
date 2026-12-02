import colors from 'tailwindcss/colors.js';

/** @type {import('tailwindcss').Config} */
export default {
  content: ['./index.html', './src/**/*.{ts,tsx}'],
  theme: {
    extend: {
      colors: {
        slate: colors.neutral,
        brand: {
          ...colors.neutral,
          600: colors.neutral[700],
          700: colors.neutral[900],
          800: colors.neutral[800]
        }
      },
      fontFamily: {
        sans: ['Inter', 'ui-sans-serif', 'system-ui', '-apple-system', 'Segoe UI', 'Roboto', 'Helvetica Neue', 'Arial', 'sans-serif'],
        mono: ['ui-monospace', 'SFMono-Regular', 'Menlo', 'Consolas', 'monospace']
      },
      boxShadow: {
        card: '0 1px 2px rgba(23, 23, 23, 0.05)',
        overlay: '0 12px 32px rgba(23, 23, 23, 0.18)'
      }
    }
  },
  plugins: []
};
