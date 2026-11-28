---

### 文本格式

- **粗体文本** 使用 `**双星号**`
- _斜体文本_ 使用 `_下划线_`
- ~~删除线~~ 使用 `~~波浪线~~`
- `行内代码` 使用反引号

### 列表

无序列表：

- 第一项
- 第二项
  - 嵌套项 A
  - 嵌套项 B
- 第三项

有序列表：

1. 规划文档结构
2. 编写内容
3. 预览并下载

### 任务列表

- [x] 打开 Markdown 编辑器
- [x] 编写一些内容
- [ ] 下载 `.md` 文件
- [ ] 分享给团队

---

## 表格

| 功能 | 支持 | 说明 |
|------|:----:|------|
| 标题 | ✅ | H1 到 H6 |
| 粗体 / 斜体 | ✅ | 完整的行内格式 |
| 代码块 | ✅ | 带语法高亮 |
| 表格 | ✅ | GFM 风格表格 |
| 数学公式 | ✅ | KaTeX 语法 |
| 任务列表 | ✅ | 复选框 |

---

## 代码块

```javascript
function greet(name) {
  return `你好，${name}！欢迎使用 MD-to.com`;
}

console.log(greet('世界'));
```

```python
def fibonacci(n):
    a, b = 0, 1
    for _ in range(n):
        yield a
        a, b = b, a + b

print(list(fibonacci(10)))
```

---

## 引用

> "预测未来最好的方式就是创造未来。"
> —— 彼得·德鲁克

---

## 数学公式

行内公式：$E = mc^2$

块级公式：

$$
\int_{0}^{\infty} e^{-x^2} dx = \frac{\sqrt{\pi}}{2}
$$

---

## 链接

- [访问 MD-to.com](https://md-to.com) 获取更多 Markdown 工具
- [Markdown 指南](https://www.markdownguide.org/) — 学习 Markdown 语法

---