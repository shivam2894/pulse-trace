import { defineConfig } from 'orval';

export default defineConfig({
  pulsetrace: {
    input: '../contracts/openapi/control-plane-v1.yaml',
    output: {
      mode: 'single',
      target: 'src/api/generated.ts',
      client: 'react-query',
    },
  },
});
