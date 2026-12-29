$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
$state = Join-Path $root '.local\daily'
if (!(Test-Path -LiteralPath "$state\origin\ca.pem")) { throw 'Run from the daily Compose deployment.' }
if (!(Get-Acl -LiteralPath $state).AreAccessRulesProtected) { throw 'Protect the daily state directory first.' }

Add-Type -AssemblyName PresentationFramework
[xml]$layout = @'
<Window xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation"
        Title="问小懂 · Sealos 北京" Width="480" SizeToContent="Height"
        WindowStartupLocation="CenterScreen" ResizeMode="NoResize" Topmost="True">
  <StackPanel Margin="22">
    <TextBlock FontSize="17" FontWeight="SemiBold">输入 FRP 共享密钥</TextBlock>
    <TextBlock Margin="0,12,0,8" TextWrapping="Wrap">请粘贴部署时填写的 frp_auth_token。不要填管理面板密码或 Cloudflare 令牌。</TextBlock>
    <PasswordBox Name="Secret" FontSize="16" Padding="6"/>
    <TextBlock Margin="0,10,0,16" TextWrapping="Wrap">保存在本机受限目录，供 Docker 中的 frpc 连接北京节点。保留 Cloudflare。</TextBlock>
    <StackPanel Orientation="Horizontal" HorizontalAlignment="Right">
      <Button Width="80" Padding="4" IsCancel="True">取消</Button>
      <Button Name="Save" Width="110" Margin="10,0,0,0" Padding="4" IsDefault="True">保存密钥</Button>
    </StackPanel>
  </StackPanel>
</Window>
'@
$dialog = [Windows.Markup.XamlReader]::Load([Xml.XmlNodeReader]::new($layout))
$box = $dialog.FindName('Secret')
$dialog.Add_ContentRendered({ [void]$box.Focus() })
$dialog.FindName('Save').Add_Click({
    if ($box.Password.Trim().Length -gt 0) { $dialog.DialogResult = $true }
})
if ($dialog.ShowDialog() -ne $true) { exit 2 }
try {
    $dir = [IO.Directory]::CreateDirectory("$state\frp")
    [IO.File]::WriteAllText((Join-Path $dir.FullName 'token'), $box.Password.Trim(), [Text.UTF8Encoding]::new($false))
} finally {
    $box.Clear()
}
