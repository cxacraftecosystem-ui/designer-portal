import nextVitals from "eslint-config-next/core-web-vitals";

const config = [
  {
    ignores: [".next/**", "node_modules/**", "next-env.d.ts"]
  },
  ...nextVitals,
  {
    rules: {
      "react-hooks/set-state-in-effect": "off"
    }
  },
  {
    files: ["lib/trace/engine/**/*.ts"],
    rules: {
      "no-restricted-properties": [
        "error",
        { object: "Math", property: "pow", message: "V8's Math.pow is not fdlibm, so Kotlin cannot match it to the bit; use DetMath.pow." },
        { object: "Math", property: "cbrt", message: "V8's Math.cbrt is not fdlibm, so Kotlin cannot match it to the bit; use DetMath.cbrt." },
        { object: "Math", property: "hypot", message: "Math.hypot is not correctly rounded and differs between engines; use DetMath.hypot." }
      ],
      "no-restricted-syntax": [
        "error",
        { selector: "BinaryExpression[operator='**']", message: "** is Math.pow; use DetMath.pow." },
        { selector: "AssignmentExpression[operator='**=']", message: "**= is Math.pow; use DetMath.pow." }
      ]
    }
  }
];

export default config;
